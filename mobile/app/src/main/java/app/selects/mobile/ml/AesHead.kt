package app.selects.mobile.ml

import android.content.Context
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * A small consumer-aesthetics model on the SigLIP 2 embedding the app already stores: trained on
 * everyday photos (EVA, AADB, CADB) rather than photo-contest data, so it sinks fog, accidental and
 * plain-information shots instead of rewarding insect macros. Microseconds per photo on the CPU.
 *
 * Graph (LayerNorm folded into W1): xhat = (x - mean) / sqrt(var + 1e-5); h = gelu_tanh(W1 xhat + b1);
 * y = W2 h + b2. Only the outputs the app uses are computed: 0 aesthetic, 1 composition, 2 quality.
 */
class AesHead private constructor(private val w1: FloatArray, private val b1: FloatArray, private val w2: FloatArray, private val b2: FloatArray) {
    data class Scores(val aesthetic: Float, val composition: Float, val quality: Float)

    fun score(embedding: FloatArray): Scores {
        require(embedding.size == IN)
        var mean = 0.0
        for (v in embedding) mean += v
        mean /= IN
        var variance = 0.0
        for (v in embedding) variance += (v - mean) * (v - mean)
        variance /= IN
        val inv = 1.0 / sqrt(variance + 1e-5)
        val x = FloatArray(IN) { ((embedding[it] - mean) * inv).toFloat() }
        val h = FloatArray(HIDDEN)
        for (o in 0 until HIDDEN) {
            var sum = b1[o]
            val row = o * IN
            for (i in 0 until IN) sum += w1[row + i] * x[i]
            h[o] = gelu(sum)
        }
        fun out(k: Int): Float {
            var sum = b2[k]
            val row = k * HIDDEN
            for (i in 0 until HIDDEN) sum += w2[row + i] * h[i]
            return sum
        }
        return Scores(out(0), out(1), out(2))
    }

    companion object {
        const val IN = 768
        const val HIDDEN = 512
        const val OUT = 49
        private const val ASSET = "models/aes_head.bin"

        @Volatile private var instance: AesHead? = null

        fun load(context: Context): AesHead? =
            instance
                ?: synchronized(this) {
                    instance ?: runCatching { context.assets.open(ASSET).use(::read) }.getOrNull()?.also { instance = it }
                }

        fun read(stream: InputStream): AesHead {
            val bytes = stream.readBytes()
            val floats = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            fun take(n: Int) = FloatArray(n).also { floats.get(it) }
            return AesHead(take(HIDDEN * IN), take(HIDDEN), take(OUT * HIDDEN), take(OUT))
        }

        private fun gelu(v: Float): Float = (0.5 * v * (1 + tanh(0.7978845608028654 * (v + 0.044715 * v * v * v)))).toFloat()
    }
}
