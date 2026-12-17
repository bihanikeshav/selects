package app.selects.mobile.look

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** One channel of brightness, 0..255, row by row. */
class Gray(val w: Int, val h: Int, val px: FloatArray) {
    /** The part from ([x0], [y0]) up to ([x1], [y1]), not included. */
    fun crop(x0: Int, y0: Int, x1: Int, y1: Int): Gray {
        val l = x0.coerceIn(0, w)
        val t = y0.coerceIn(0, h)
        val cw = (x1.coerceIn(0, w) - l).coerceAtLeast(0)
        val ch = (y1.coerceIn(0, h) - t).coerceAtLeast(0)
        val out = FloatArray(cw * ch)
        for (y in 0 until ch) System.arraycopy(px, (t + y) * w + l, out, y * cw, cw)
        return Gray(cw, ch, out)
    }

    companion object {
        fun of(w: Int, h: Int, argb: IntArray): Gray =
            Gray(w, h, FloatArray(w * h) { i ->
                val p = argb[i]
                0.299f * ((p shr 16) and 255) + 0.587f * ((p shr 8) and 255) + 0.114f * (p and 255)
            })
    }
}

/**
 * How sharp a picture is, from how steep its edges are.
 *
 * An edge is a change of brightness over four pixels. Its steepness is the largest change between
 * two neighbouring pixels on the way, as a share of the whole change: 1 when the edge is a single
 * step, a quarter or less when it is a slow ramp. Brightness and contrast cancel out, so a pale
 * portrait can be sharp, and bright lights out of focus are not. Only the middle of an edge counts:
 * beside it the change over four pixels misses part of the edge, and a slow one would look steep.
 *
 * It is looked at in four directions. Shake leaves the edges along the movement steep and makes
 * the others slow; a missed focus makes them all slow.
 *
 * Tried on 1,000 photos and 227 faces from one trip, and on 45 of them blurred and shaken on purpose.
 */
object Focus {
    /** The whole picture is judged this long. */
    const val LONG = 1024
    /** With no edges to measure there is no sign of blur either. */
    const val UNKNOWN = 0.6f

    private const val TILES = 6
    private const val TILE_EDGES = 12
    private const val FACE_EDGES = 8
    /** The edge that counts: this share of them is no steeper. */
    private const val TILE_SHARE = 0.7f
    private const val FACE_SHARE = 0.8f
    private const val STRONG_EDGES = 40f
    private const val FACE_PLAIN = 60
    private const val BEST_TILES = 3
    /** Fewer parts than this with edges both ways do not prove shake. */
    private const val SHAKE_TILES = 6
    private const val STILL_TILES = 2
    private const val STILL = 0.65f
    /** Changes smaller than this, out of 255, are not edges. */
    private const val EDGE = 6f
    /** How far above the noise an edge must be. */
    private const val OVER_NOISE = 6f

    /** [score] 0 blurred to 1 sharp, of the sharpest parts; null without edges. [motion] 0..1: steep one way only. */
    data class Frame(val score: Float?, val motion: Float)

    /** In one direction, for every pixel: the change over four pixels where it is largest, else 0, and the largest single step on the way. */
    private class Steps(val whole: FloatArray, val single: FloatArray, val wholeNoise: Float, val singleNoise: Float)

    private val ACROSS = intArrayOf(1, 1, 0, -1)
    private val DOWN = intArrayOf(0, 1, 1, 1)

    /** The mean of the 4 by 4 pixels around each, so a change over four pixels is not a speck. */
    private fun average(g: Gray): FloatArray {
        val (w, h) = g.w to g.h
        val rows = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var sum = 0f
            for (k in -2..1) sum += g.px[y * w + (x + k).coerceIn(0, w - 1)]
            rows[y * w + x] = sum
        }
        val out = FloatArray(w * h)
        for (y in 0 until h) for (k in -2..1) {
            val from = (y + k).coerceIn(0, h - 1) * w
            for (x in 0 until w) out[y * w + x] += rows[from + x] / 16
        }
        return out
    }

    private fun steps(g: Gray, smooth: FloatArray, noise: Float, way: Int): Steps {
        val (w, h) = g.w to g.h
        val dx = ACROSS[way]
        val dy = DOWN[way]
        fun at(x: Int, y: Int) = (if (y < 0) 0 else if (y >= h) h - 1 else y) * w + (if (x < 0) 0 else if (x >= w) w - 1 else x)
        val whole = FloatArray(w * h)
        val one = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            whole[i] = abs(smooth[at(x + 4 * dx, y + 4 * dy)] - smooth[i])
            one[i] = abs(g.px[at(x + dx, y + dy)] - g.px[i])
        }
        val middle = FloatArray(w * h)
        val single = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val here = whole[y * w + x]
            if (here <= EDGE) continue
            var k = -4
            while (k <= 4 && whole[at(x + k * dx, y + k * dy)] <= here) k++
            if (k <= 4) continue
            middle[y * w + x] = here
            var most = 0f
            for (n in -2..4) most = max(most, one[at(x + n * dx, y + n * dy)])
            single[y * w + x] = most
        }
        return Steps(middle, single, noise * sqrt(2f) / 4, noise * sqrt(2f))
    }

    /**
     * The noise of one pixel: how far pixels lie off the line between their two neighbours, where they
     * do so least. A slow change of light does not count, so a face with no flat part is read right.
     */
    private fun noise(g: Gray): Float {
        val (w, h) = g.w to g.h
        val off = FloatArray(((w - 2) * h + w * (h - 2)).coerceAtLeast(0) / 5 + 2)
        var n = 0
        var i = 0
        for (y in 0 until h) for (x in 1 until w - 1) if (i++ % 5 == 0) off[n++] = abs(g.px[y * w + x - 1] - 2 * g.px[y * w + x] + g.px[y * w + x + 1])
        for (y in 1 until h - 1) for (x in 0 until w) if (i++ % 5 == 0) off[n++] = abs(g.px[(y - 1) * w + x] - 2 * g.px[y * w + x] + g.px[(y + 1) * w + x])
        if (n == 0) return 0f
        java.util.Arrays.sort(off, 0, n)
        // A quarter of normal noise lies within 0.3186 of its spread; this sum has a spread of root 6 pixels.
        return quantile(off, 0.25f, n) / (0.3186f * sqrt(6f))
    }

    private fun quantile(sorted: FloatArray, q: Float, size: Int = sorted.size): Float {
        val at = q * (size - 1)
        val i = at.toInt()
        return if (i + 1 >= size) sorted[size - 1] else sorted[i] + (at - i) * (sorted[i + 1] - sorted[i])
    }

    /** How steep the edges among the pixels [at] are: the share [part] of them is no steeper. Null with fewer than [least]. */
    private fun steepness(s: Steps, at: IntArray, count: Int, least: Int, part: Float, strongest: Boolean): Float? {
        val limit = max(EDGE, OVER_NOISE * s.wholeNoise)
        var n = 0
        val edges = IntArray(count)
        for (k in 0 until count) if (s.whole[at[k]] > limit) edges[n++] = at[k]
        if (n < least) return null
        val from =
            if (!strongest) 0f
            else FloatArray(n) { s.whole[edges[it]] }.also { it.sort() }.let { quantile(it, 1 - min(1f, max(0.25f, STRONG_EDGES / n))) }
        var m = 0
        val share = FloatArray(n)
        for (k in 0 until n) {
            val i = edges[k]
            if (s.whole[i] >= from) share[m++] = max(0f, s.single[i] - 1.5f * s.singleNoise) / s.whole[i]
        }
        java.util.Arrays.sort(share, 0, m)
        return quantile(share, part, m)
    }

    /** The whole picture: sharp when a few parts of it are. */
    fun frame(g: Gray): Frame {
        if (g.w < 4 * TILES || g.h < 4 * TILES) return Frame(null, 0f)
        val smooth = average(g)
        val noise = noise(g)
        val steep = Array(TILES * TILES) { arrayOfNulls<Float>(4) }
        val at = IntArray((g.w / TILES + 1) * (g.h / TILES + 1))
        // One direction after the other: each needs two arrays as large as the picture.
        for (d in 0 until 4) {
            val way = steps(g, smooth, noise, d)
            for (t in steep.indices) {
                var n = 0
                for (y in t / TILES * g.h / TILES until (t / TILES + 1) * g.h / TILES)
                    for (x in t % TILES * g.w / TILES until (t % TILES + 1) * g.w / TILES) at[n++] = y * g.w + x
                steep[t][d] = steepness(way, at, n, TILE_EDGES, TILE_SHARE, strongest = true)
            }
        }
        val best = steep.mapNotNull { t -> t.filterNotNull().maxOrNull() }.sortedDescending().take(BEST_TILES)
        if (best.isEmpty()) return Frame(null, 0f)
        return Frame(((best.average() - 0.26) / 0.50).toFloat().coerceIn(0f, 1f), shake(steep))
    }

    /** Steep along one line and slow across it, in most parts of the picture and with no part sharp both ways. */
    private fun shake(steep: Array<Array<Float?>>): Float {
        var most = 0.0
        for (a in 0..1) {
            val both = steep.mapNotNull { t -> t[a]?.let { p -> t[a + 2]?.let { q -> p to q } } }
            if (both.size < SHAKE_TILES) continue
            val lean = both.map { (p, q) -> ln(max(p, 0.1f) / max(q, 0.1f).toDouble()) }.sorted()
            val middle = if (lean.size % 2 == 1) lean[lean.size / 2] else (lean[lean.size / 2 - 1] + lean[lean.size / 2]) / 2
            // A few parts clearly sharp both ways: the camera was still.
            if (both.count { (p, q) -> min(p, q) > STILL } >= STILL_TILES) continue
            val sharp = both.count { (p, q) -> min(p, q) > 0.38f }
            most = max(most, abs(middle) * (1 - sharp / both.size.toDouble()))
        }
        return (most / 0.35).toFloat().coerceIn(0f, 1f)
    }

    /**
     * A face, cut to its box: 0 blurred to 1 sharp, or null when it shows too little. Only an oval
     * well inside counts, since hair and what is behind may be sharp when the face is not. The slowest
     * direction decides: a shaken face is still steep in the others.
     */
    fun face(g: Gray): Float? {
        if (g.w < 8 || g.h < 8) return null
        fun inside(x: Int, y: Int): Boolean {
            val u = ((x + 0.5f) / g.w - 0.5f) / 0.40f
            val v = ((y + 0.5f) / g.h - 0.5f) / 0.42f
            return u * u + v * v <= 1
        }
        val at = IntArray(g.w * g.h)
        val smooth = average(g)
        val noise = noise(g)
        val steep = (0 until 4).mapNotNull { way ->
            var n = 0
            // Both ends of the edge lie inside.
            for (y in 0 until g.h) for (x in 0 until g.w) if (inside(x, y) && inside(x + 4 * ACROSS[way], y + 4 * DOWN[way])) at[n++] = y * g.w + x
            steepness(steps(g, smooth, noise, way), at, n, FACE_EDGES, FACE_SHARE, strongest = false)
        }
        // A face this large has eyes and a mouth: with no edge at all it is a blur.
        if (steep.isEmpty()) return if (min(g.w, g.h) >= FACE_PLAIN) 0f else null
        return ((steep.min() - 0.32f) / 0.16f).coerceIn(0f, 1f)
    }
}
