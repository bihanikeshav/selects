package app.selects.mobile

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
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
                (54 * ((p shr 16) and 255) + 183 * ((p shr 8) and 255) + 19 * (p and 255)) / 256f
            })
    }
}

/**
 * How sharp a picture is, from how wide its edges are. Contrast does not matter: a soft portrait can
 * be in focus, and a blurred street full of lights is not.
 *
 * The method and its constants come from Pelli Instant's cull-analysis
 * (https://github.com/Synapsr/Pelli-Instant), MIT License, Copyright (c) 2026 Synapsr; see
 * third_party/pelli-instant. It follows Zhuo and Sim, "Defocus map estimation from a single image"
 * (2011): each edge is compared with itself blurred by a known amount.
 *
 * Widths are in pixels of a picture 1024 px long.
 */
object Focus {
    /** The picture this is calibrated for: its longer side, in pixels. */
    const val LONG = 1024
    /** With no edges to measure there is no sign of blur either. */
    const val UNKNOWN = 0.6f

    private const val BINS = 48
    private const val S_MIN = 0.25
    private const val S_MAX = 8.0
    private const val GAMMA = 4.0
    private const val NOISE_K = 5f
    private const val EDGE_MIN = 1.2f
    private const val CLIP_HIGH = 252f
    private const val CLIP_LOW = 2f
    private const val MIN_SIDE = 8
    private const val TILE = 128
    private const val TILE_EDGES = 24f
    private const val TILE_DENSITY = 0.002f
    private const val PEAK_TILES = 2
    private const val EVIDENCE = 0.15f
    private const val FRAME_EDGES = 80f
    private const val REGION_EDGES = 25f
    private const val REGION_Q = 0.20
    private const val REGION_DIR_EDGES = 40
    private const val REGION_DIR_Q = 0.10
    private const val MOTION_Q = 0.25
    private const val MOTION_EDGES = 40
    private const val MOTION_TILE_EDGES = 15
    private const val MOTION_TILES = 3f
    private const val MOTION_SHARP = 0.45f
    private const val VETO_TILES = 2
    private const val VETO_SHARE = 0.15f
    private val MOTION_FROM = ln(1.35f)
    private val MOTION_FULL = ln(2.2f)
    private const val R2_MAX = 9f
    private const val LUT = 4096

    /** [score] 0 blurred to 1 sharp, of the sharpest parts. [motion] 0..1: edges are wide one way only. */
    data class Frame(val score: Float, val width: Float?, val motion: Float, val edges: Int)

    /** Noise of the edge strength after and before blurring, measured where the picture is flattest. */
    class Noise(val blurred: Float, val fine: Float)

    private val ratio = (S_MAX / S_MIN).pow(1.0 / BINS)

    private fun widthAt(position: Double) = (S_MIN * ratio.pow(position)).toFloat()

    internal fun score(width: Float): Float = if (!width.isFinite()) 0f else (1 / (1 + max(0f, width).toDouble().pow(GAMMA))).toFloat()

    private fun erf(v: Double): Double {
        val x = abs(v)
        val t = 1 / (1 + 0.3275911 * x)
        val y = 1 - ((((1.061405429 * t - 1.453152027) * t + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * exp(-x * x)
        return if (v < 0) -y else y
    }

    private fun area(t: Double) = t * 0.5 * (1 + erf(t / sqrt(2.0))) + exp(-0.5 * t * t) / sqrt(2 * PI)

    /** How much weaker an ideal edge, blurred by [s], gets when blurred once more. */
    internal fun simulate(s: Double): Double {
        val n = 56
        fun conv(p: DoubleArray, k: DoubleArray): DoubleArray {
            val r = k.size / 2
            return DoubleArray(n) { i -> k.indices.sumOf { j -> k[j] * p[(i + j - r).coerceIn(0, n - 1)] } }
        }
        val pre = doubleArrayOf(0.25, 0.5, 0.25)
        val five = doubleArrayOf(1 / 16.0, 4 / 16.0, 6 / 16.0, 4 / 16.0, 1 / 16.0)
        var sum = 0.0
        for (phase in 0 until 8) {
            val x0 = n / 2 + phase / 8.0 - 0.5
            val p = DoubleArray(n) { s * (area((it + 0.5 - x0) / s) - area((it - 0.5 - x0) / s)) }
            val g = conv(p, pre)
            val b = conv(conv(g, five), five)
            var best = 0.0
            var at = 1.0
            for (i in 6 until n - 6) {
                val gb = abs(b[i + 1] - b[i - 1]) / 2
                if (gb > best) {
                    best = gb
                    at = abs(g[i + 1] - g[i - 1]) / 2 / gb
                }
            }
            sum += at
        }
        return sum / 8
    }

    /** Squared ratio of edge strengths to the bin of the edge's width. */
    private val bins: ByteArray by lazy {
        val m = 400
        val lo = 0.1
        val hi = 16.0
        val s = DoubleArray(m) { lo * (hi / lo).pow(it / (m - 1.0)) }
        val r = DoubleArray(m) { simulate(s[it]) }
        for (j in m - 2 downTo 0) r[j] = max(r[j], r[j + 1])
        val step = ln(ratio)
        ByteArray(LUT) { e ->
            val want = sqrt(1 + (e + 0.5) / LUT * (R2_MAX - 1))
            val j = r.indexOfFirst { it <= want }
            val width =
                when (j) {
                    -1 -> hi
                    0 -> s[0]
                    else -> {
                        val t = if (r[j - 1] > r[j]) (r[j - 1] - want) / (r[j - 1] - r[j]) else 0.0
                        exp(ln(s[j - 1]) + t * (ln(s[j]) - ln(s[j - 1])))
                    }
                }
            floor(ln(width / S_MIN) / step).coerceIn(0.0, BINS - 1.0).toInt().toByte()
        }
    }

    private fun bin(r2: Float): Int =
        when {
            r2 >= R2_MAX -> 0
            r2 <= 1f -> BINS - 1
            else -> bins[((r2 - 1) / (R2_MAX - 1) * LUT).toInt().coerceAtMost(LUT - 1)].toInt()
        }

    private fun quantile(h: IntArray, q: Double): Float? {
        val n = h.sum()
        if (n == 0) return null
        val target = q * n
        var sum = 0.0
        for (k in 0 until BINS) {
            val c = h[k]
            if (c > 0 && sum + c >= target) return widthAt(k + ((target - sum) / c).coerceIn(0.0, 1.0))
            sum += c
        }
        return widthAt(BINS.toDouble())
    }

    /** Counts of |values|, to read the noise from the flattest quarter. */
    private class Flat(private val step: Float) {
        private val counts = IntArray(2049)
        private var n = 0

        fun add(v: Float) {
            counts[(abs(v) / step).toInt().coerceAtMost(2048)]++
            n++
        }

        fun sigma(): Float {
            if (n < 64) return 0f
            val target = n * 0.25f
            var sum = 0
            for (k in counts.indices) {
                val c = counts[k]
                if (c > 0 && sum + c >= target) return (k + (target - sum) / c) * step / 0.318639f
                sum += c
            }
            return 0f
        }
    }

    private fun blur(g: Gray, kernel: FloatArray): FloatArray {
        val w = g.w
        val h = g.h
        val r = kernel.size / 2
        val tmp = FloatArray(w * h)
        val row = FloatArray(w + 2 * r)
        for (y in 0 until h) {
            val o = y * w
            System.arraycopy(g.px, o, row, r, w)
            for (k in 0 until r) {
                row[k] = g.px[o]
                row[w + r + k] = g.px[o + w - 1]
            }
            for (x in 0 until w) {
                var v = kernel[r] * row[x + r]
                for (k in 0 until r) v += kernel[k] * (row[x + k] + row[x + 2 * r - k])
                tmp[o + x] = v
            }
        }
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val o = y * w
            for (k in 0 until r) {
                val a = (y - r + k).coerceAtLeast(0) * w
                val b = (y + r - k).coerceAtMost(h - 1) * w
                val f = kernel[k]
                for (x in 0 until w) out[o + x] += f * (tmp[a + x] + tmp[b + x])
            }
            val f = kernel[r]
            for (x in 0 until w) out[o + x] += f * tmp[o + x]
        }
        return out
    }

    private val THREE = floatArrayOf(.25f, .5f, .25f)
    private val ELEVEN = floatArrayOf(1f, 10f, 45f, 120f, 210f, 252f, 210f, 120f, 45f, 10f, 1f).also { k -> for (i in k.indices) k[i] /= 1024f }

    private fun gx(p: FloatArray, w: Int, i: Int) = (p[i - w + 1] + 2 * p[i + 1] + p[i + w + 1] - p[i - w - 1] - 2 * p[i - 1] - p[i + w - 1]) * .125f

    private fun gy(p: FloatArray, w: Int, i: Int) = (p[i + w - 1] + 2 * p[i + w] + p[i + w + 1] - p[i - w - 1] - 2 * p[i - w] - p[i - w + 1]) * .125f

    /** Edge widths counted per tile and direction (across, two diagonals, down). */
    private class Edges(val tiles: Int) {
        val hist = Array(tiles * 4) { IntArray(BINS) }
        val pixels = IntArray(tiles)

        fun tile(t: Int): IntArray = IntArray(BINS).also { h -> for (d in 0 until 4) for (k in 0 until BINS) h[k] += hist[t * 4 + d][k] }

        fun direction(d: Int): IntArray = IntArray(BINS).also { h -> for (t in 0 until tiles) for (k in 0 until BINS) h[k] += hist[t * 4 + d][k] }
    }

    private fun noise(fine: FloatArray, blurred: FloatArray, w: Int, h: Int): Noise {
        val b = Flat(.002f)
        val f = Flat(.02f)
        val step = if (h < 256) 2 else 4
        for (y in 1 until h - 1 step step) for (x in 1 until w - 1 step 2) {
            b.add(gx(blurred, w, y * w + x))
            f.add(gx(fine, w, y * w + x))
        }
        return Noise(b.sigma(), f.sigma())
    }

    /** The noise around a small part, which has no flat quarter of its own. */
    fun noise(g: Gray): Noise? = if (g.w < MIN_SIDE || g.h < MIN_SIDE) null else noise(blur(g, THREE), blur(g, ELEVEN), g.w, g.h)

    private fun edges(g: Gray, nx: Int, ny: Int, known: Noise?): Edges? {
        val w = g.w
        val h = g.h
        if (w < MIN_SIDE || h < MIN_SIDE) return null
        val fine = blur(g, THREE)
        val blurred = blur(g, ELEVEN)
        val noise = known ?: noise(fine, blurred, w, h)
        val strong = FloatArray(w * h)
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val a = gx(blurred, w, i)
            val b = gy(blurred, w, i)
            strong[i] = a * a + b * b
        }
        val out = Edges(nx * ny)
        val tx = IntArray(w) { it * nx / w }
        for (y in 1 until h - 1) for (x in 1 until w - 1) out.pixels[y * ny / h * nx + tx[x]]++
        val least = max(EDGE_MIN, NOISE_K * noise.blurred).let { it * it }
        val noiseFine = 2 * noise.fine * noise.fine
        val noiseBlurred = 2 * noise.blurred * noise.blurred
        val src = g.px
        for (y in 2 until h - 2) {
            val row = y * ny / h * nx
            for (x in 2 until w - 2) {
                val i = y * w + x
                val m = strong[i]
                if (m <= least) continue
                val bx = gx(blurred, w, i)
                val by = gy(blurred, w, i)
                val direction =
                    when {
                        abs(by) <= abs(bx) * .41421357f -> 0
                        abs(bx) <= abs(by) * .41421357f -> 2
                        (bx > 0) == (by > 0) -> 1
                        else -> 3
                    }
                val d = when (direction) { 0 -> 1; 1 -> w + 1; 2 -> w; else -> w - 1 }
                if (m < strong[i - d] || m <= strong[i + d]) continue
                // Beside pure white or black the edge looks harder than it is.
                val c0 = src[i]
                val c1 = src[i - 2 * d]
                val c2 = src[i + 2 * d]
                if (max(c0, max(c1, c2)) >= CLIP_HIGH || min(c0, min(c1, c2)) <= CLIP_LOW) continue
                val fx = gx(fine, w, i)
                val fy = gy(fine, w, i)
                val before = fx * fx + fy * fy - noiseFine
                val after = m - noiseBlurred
                if (before <= 0 || after <= 0) continue
                out.hist[(row + tx[x]) * 4 + direction][bin(before / after)]++
            }
        }
        return out
    }

    /** The whole picture: sharp when any part of it is. */
    fun frame(g: Gray): Frame {
        val nx = (g.w / TILE.toFloat()).roundToInt().coerceIn(1, 16)
        val ny = (g.h / TILE.toFloat()).roundToInt().coerceIn(1, 16)
        val e = edges(g, nx, ny, null) ?: return Frame(UNKNOWN, null, 0f, 0)
        val valid = ArrayList<Pair<Float, Int>>()
        val all = IntArray(BINS)
        for (t in 0 until e.tiles) {
            val h = e.tile(t)
            val n = h.sum()
            for (k in 0 until BINS) all[k] += h[k]
            if (n >= max(TILE_EDGES, e.pixels[t] * TILE_DENSITY)) quantile(h, .5)?.let { valid += it to n }
        }
        valid.sortBy { it.first }
        val total = all.sum()
        val width: Float?
        val evidence: Int
        if (valid.isNotEmpty()) {
            val k = min(PEAK_TILES, valid.size)
            width = exp(valid.take(k).sumOf { ln(it.first.toDouble()) } / k).toFloat()
            evidence = valid.take(ceil(valid.size * EVIDENCE).toInt().coerceIn(k, valid.size)).sumOf { it.second }
        } else {
            width = quantile(all, .25)
            evidence = total
        }
        val sure = evidence / (evidence + FRAME_EDGES)
        val score = if (width == null) UNKNOWN else sure * score(width) + (1 - sure) * UNKNOWN
        return Frame(score.coerceIn(0f, 1f), width, motion(e), total)
    }

    /** Shake and movement widen edges one way only; a missed focus widens them all. */
    private fun motion(e: Edges): Float {
        var most = 0f
        for (a in 0..1) {
            val b = a + 2
            val ha = e.direction(a)
            val hb = e.direction(b)
            if (ha.sum() < MOTION_EDGES || hb.sum() < MOTION_EDGES) continue
            val whole = ln(quantile(ha, MOTION_Q)!! / quantile(hb, MOTION_Q)!!)
            val votes = ArrayList<Pair<Float, Float>>()
            var sharp = 0
            for (t in 0 until e.tiles) {
                val ta = e.hist[t * 4 + a]
                val tb = e.hist[t * 4 + b]
                if (ta.sum() < MOTION_TILE_EDGES || tb.sum() < MOTION_TILE_EDGES) continue
                val wa = quantile(ta, MOTION_Q)!!
                val wb = quantile(tb, MOTION_Q)!!
                votes += min(wa, wb) to ln(wa / wb)
                if (max(wa, wb) <= MOTION_SHARP) sharp++
            }
            // Shake leaves nothing sharp both ways: where something is, the rest is hair, fur or a wall.
            if (votes.isEmpty() || (sharp >= VETO_TILES && sharp >= VETO_SHARE * votes.size)) continue
            votes.sortBy { it.first }
            val k = ceil(votes.size * .5).toInt()
            val some = votes.take(k).map { it.second }.sorted()
            val tiles = if (k % 2 == 1) some[k / 2] else (some[k / 2 - 1] + some[k / 2]) / 2
            val agreed = if (whole * tiles > 0) min(abs(whole), abs(tiles)) else 0f
            most = max(most, k / (k + MOTION_TILES) * ((agreed - MOTION_FROM) / (MOTION_FULL - MOTION_FROM)).coerceIn(0f, 1f))
        }
        return most
    }

    /** One part, such as a face: its sharpest fifth, and never sharper than its more blurred direction. */
    fun region(g: Gray, noise: Noise?): Frame {
        val e = edges(g, 1, 1, noise) ?: return Frame(UNKNOWN, null, 0f, 0)
        val all = e.tile(0)
        val n = all.sum()
        var width = quantile(all, REGION_Q) ?: return Frame(UNKNOWN, null, 0f, 0)
        for (a in 0..1) {
            val ha = e.hist[a]
            val hb = e.hist[a + 2]
            if (ha.sum() >= REGION_DIR_EDGES && hb.sum() >= REGION_DIR_EDGES) width = max(width, max(quantile(ha, REGION_DIR_Q)!!, quantile(hb, REGION_DIR_Q)!!))
        }
        val sure = n / (n + REGION_EDGES)
        return Frame((sure * score(width) + (1 - sure) * UNKNOWN).coerceIn(0f, 1f), width, 0f, n)
    }
}
