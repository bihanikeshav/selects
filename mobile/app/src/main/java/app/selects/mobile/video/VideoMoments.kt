package app.selects.mobile.video

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.core.net.toUri
import app.selects.mobile.ml.Engines
import app.selects.mobile.ml.ImageInput
import app.selects.mobile.ml.ModelStore
import app.selects.mobile.ml.Smarts
import app.selects.mobile.ml.SmartsStore
import app.selects.mobile.ml.Taste
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The good part of a long video: frames sampled across it, each scored for how good it looks (the
 * same light-and-composition direction the photo picks use, on SigLIP) and how steady and sharp it
 * is, then the best stretch of [windowFor] length. About one frame a second, at most [MAX_FRAMES],
 * so a ten-minute clip costs a few seconds on the NPU.
 */
object VideoMoments {
    const val MAX_FRAMES = 160
    /** Worth looking for a good part only in videos at least this long. */
    const val MIN_LENGTH_MS = 60_000L

    data class Moment(val fromMs: Long, val toMs: Long)

    /** 15 to 30 seconds: long enough to keep the moment, short enough to be a fraction of the file. */
    fun windowFor(durationMs: Long): Long = (durationMs * 0.15).toLong().coerceIn(15_000L, 30_000L)

    /** Sample times, evenly spread, at least a second apart. */
    fun samples(durationMs: Long): List<Long> {
        if (durationMs <= 0) return emptyList()
        val step = max(1_000L, durationMs / MAX_FRAMES)
        return (0 until (durationMs / step).toInt()).map { it * step + step / 2 }
    }

    /**
     * The window of [windowMs] whose frames score best on average. [times] ascending; ties go to
     * the earlier window. Null when there is nothing to choose from.
     */
    fun bestWindow(times: List<Long>, scores: List<Double>, windowMs: Long, durationMs: Long): Moment? {
        if (times.isEmpty() || times.size != scores.size) return null
        var best: Moment? = null
        var bestMean = Double.NEGATIVE_INFINITY
        for (i in times.indices) {
            val start = times[i]
            val end = start + windowMs
            if (end > durationMs + 500 && best != null) break
            var sum = 0.0
            var n = 0
            var j = i
            while (j < times.size && times[j] < end) {
                sum += scores[j]
                n++
                j++
            }
            val mean = sum / n
            if (mean > bestMean + 1e-9) {
                bestMean = mean
                // Start a little before the first good frame, so the moment is not cut into.
                val from = (start - 1_000).coerceAtLeast(0)
                best = Moment(from, min(durationMs, from + windowMs))
            }
        }
        return best
    }

    /** Standardised scores: each part counts by how it varies within this video, not absolutely. */
    fun combine(taste: List<Double>, sharp: List<Double>, steady: List<Double>): List<Double> {
        fun z(v: List<Double>): List<Double> {
            val m = v.average()
            val sd = sqrt(v.sumOf { (it - m) * (it - m) } / v.size).coerceAtLeast(1e-9)
            return v.map { (it - m) / sd }
        }
        val a = z(taste)
        val b = z(sharp)
        val c = z(steady)
        return a.indices.map { 1.0 * a[it] + 0.5 * b[it] + 0.5 * c[it] }
    }

    /**
     * Finds the good part of [video], or null when it cannot be read. Without the photo model it goes
     * by how sharp and steady the video is.
     */
    fun find(context: Context, video: Video, windowMs: Long = windowFor(video.durationMs)): Moment? {
        val store = ModelStore(context)
        val installed = store.catalog()?.models?.firstOrNull { it.id == Smarts.SIGLIP_IMAGE }?.let { Smarts.installedModel(store, it) }
        val direction = Taste.load(context)
        val times = samples(video.durationMs)
        if (times.size < 4) return null
        val engine = if (installed != null && direction != null) runCatching { Engines.open(context, installed.first, installed.second) }.getOrNull() else null
        val taste = ArrayList<Double>()
        val sharp = ArrayList<Double>()
        val steady = ArrayList<Double>()
        val kept = ArrayList<Long>()
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, video.uri.toUri())
            run {
                var previous: FloatArray? = null
                var before: FloatArray? = null
                for (t in times) {
                    val frame = retriever.getScaledFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 256, 256) ?: continue
                    try {
                        val e = engine?.let { SmartsStore.unit(it.run(ImageInput.pixels(frame, installed!!.first.input)).copyOf()) }
                        val gray = gray(frame)
                        taste += if (e != null) Taste.score(direction!!, e).toDouble() else 0.0
                        sharp += detail(gray)
                        // Steady: the frame looks like the one before (no whip pans or pocket shots).
                        steady +=
                            if (e != null) previous?.let { p -> e.indices.sumOf { (e[it] * p[it]).toDouble() } } ?: 1.0
                            else before?.takeIf { it.size == gray.first.size }?.let { p -> -p.indices.sumOf { abs(p[it] - gray.first[it]).toDouble() } / p.size } ?: 0.0
                        previous = e
                        before = gray.first
                        kept += t
                    } finally {
                        frame.recycle()
                    }
                }
            }
        } catch (_: Exception) {
            return null
        } finally {
            runCatching { retriever.release() }
            runCatching { engine?.close() }
        }
        if (kept.size < 4) return null
        return bestWindow(kept, combine(taste, sharp, steady), windowMs, video.durationMs)
    }

    private fun gray(b: Bitmap): Pair<FloatArray, Int> {
        val w = b.width
        val h = b.height
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        return FloatArray(w * h) { i -> val c = px[i]; (0.3f * (c shr 16 and 255) + 0.59f * (c shr 8 and 255) + 0.11f * (c and 255)) } to w
    }

    /** Mean absolute difference between neighbouring pixels: higher is sharper. */
    private fun detail(image: Pair<FloatArray, Int>): Double {
        val (g, w) = image
        if (w < 2) return 0.0
        var sum = 0.0
        var n = 0
        for (i in 1 until g.size) if (i % w != 0) {
            sum += abs(g[i] - g[i - 1])
            n++
        }
        return if (n == 0) 0.0 else sum / n
    }
}
