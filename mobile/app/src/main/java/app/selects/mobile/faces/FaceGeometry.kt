package app.selects.mobile.faces

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A detected face in preview pixels: box [left], [top], [right], [bottom] and five landmarks
 * (left eye, right eye, nose, left and right mouth corner, as seen in the image) in [points] as
 * x0, y0, x1, y1, ...
 */
class Detection(
    val score: Float,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val points: FloatArray,
) {
    val width: Float
        get() = right - left

    /** The same face in an image [k] times larger (a sharper preview of the same photo). */
    fun scaled(k: Float) = Detection(score, left * k, top * k, right * k, bottom * k, FloatArray(points.size) { points[it] * k })

    val height: Float
        get() = bottom - top

    /** The same face: more than a third of the two boxes together is in both. */
    fun overlaps(other: Detection): Boolean {
        val x = min(right, other.right) - max(left, other.left)
        val y = min(bottom, other.bottom) - max(top, other.top)
        return x > 0 && y > 0 && 3 * x * y > width * height + other.width * other.height - x * y
    }

    /**
     * How far the head is turned, from the nose's offset to the eyes' midpoint: about 0 frontal,
     * 1 in profile. Embeddings of turned faces are unreliable.
     */
    val yaw: Float
        get() {
            val eye = dist(points[0], points[1], points[2], points[3])
            val midX = (points[0] + points[2]) / 2
            return min(1f, abs(points[4] - midX) / max(eye, 1e-3f) * 1.4f)
        }
}

internal fun dist(x0: Float, y0: Float, x1: Float, y1: Float): Float {
    val dx = x1 - x0
    val dy = y1 - y0
    return sqrt(dx * dx + dy * dy)
}

object FaceGeometry {
    /** ArcFace's 112x112 template: eyes, nose, mouth corners. MobileFaceNet was trained on it. */
    val ARCFACE =
        floatArrayOf(38.2946f, 51.6963f, 73.5318f, 51.5014f, 56.0252f, 71.7366f, 41.5493f, 92.3655f, 70.7299f, 92.2041f)

    /** Detector output cell size in input pixels. */
    const val STRIDE = 8

    /**
     * Decodes the detector's single output, [1, 15, cells, cells] (channels first), into faces in
     * preview pixels. The input was the preview scaled by [scale] and placed at the top-left of
     * the square input. Local maxima above [threshold], then non-maximum suppression at [iou].
     */
    fun decode(out: FloatArray, cells: Int, scale: Float, threshold: Float = 0.55f, iou: Float = 0.3f, maxFaces: Int = 64): List<Detection> {
        val plane = cells * cells
        require(out.size >= 15 * plane) { "Detector output ${out.size} is smaller than 15x$cells x $cells" }
        val found = ArrayList<Detection>()
        for (cy in 0 until cells) for (cx in 0 until cells) {
            val i = cy * cells + cx
            val p = out[i]
            if (p < threshold) continue
            // A peak in its 3x3 neighbourhood (ties keep the first).
            var peak = true
            loop@ for (dy in -1..1) for (dx in -1..1) {
                if (dx == 0 && dy == 0) continue
                val x = cx + dx
                val y = cy + dy
                if (x < 0 || y < 0 || x >= cells || y >= cells) continue
                if (out[y * cells + x] > p) {
                    peak = false
                    break@loop
                }
            }
            if (!peak) continue
            val k = STRIDE / scale
            val l = (cx - out[plane + i]) * k
            val t = (cy - out[2 * plane + i]) * k
            val r = (cx + out[3 * plane + i]) * k
            val b = (cy + out[4 * plane + i]) * k
            val pts = FloatArray(10)
            for (j in 0 until 5) {
                pts[2 * j] = (out[(5 + j) * plane + i] + cx) * k
                pts[2 * j + 1] = (out[(10 + j) * plane + i] + cy) * k
            }
            found += Detection(p, min(l, r), min(t, b), max(l, r), max(t, b), pts)
        }
        found.sortByDescending { it.score }
        val keep = ArrayList<Detection>()
        for (d in found) {
            if (keep.size >= maxFaces) break
            if (keep.none { overlap(it, d) > iou }) keep += d
        }
        return keep
    }

    fun overlap(a: Detection, b: Detection): Float {
        val w = min(a.right, b.right) - max(a.left, b.left)
        val h = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (w <= 0 || h <= 0) return 0f
        val inter = w * h
        return inter / (a.width * a.height + b.width * b.height - inter)
    }

    /**
     * The similarity transform (rotation, uniform scale, translation) that best maps [src] points
     * onto [dst] points in the least-squares sense (Umeyama, no reflection). Returns
     * [a, b, tx, ty] for x' = a*x - b*y + tx, y' = b*x + a*y + ty.
     */
    fun similarity(src: FloatArray, dst: FloatArray): FloatArray {
        val n = src.size / 2
        var sx = 0.0
        var sy = 0.0
        var dx = 0.0
        var dy = 0.0
        for (i in 0 until n) {
            sx += src[2 * i]
            sy += src[2 * i + 1]
            dx += dst[2 * i]
            dy += dst[2 * i + 1]
        }
        sx /= n
        sy /= n
        dx /= n
        dy /= n
        var num1 = 0.0
        var num2 = 0.0
        var den = 0.0
        for (i in 0 until n) {
            val x = src[2 * i] - sx
            val y = src[2 * i + 1] - sy
            val u = dst[2 * i] - dx
            val v = dst[2 * i + 1] - dy
            num1 += x * u + y * v
            num2 += x * v - y * u
            den += x * x + y * y
        }
        if (den == 0.0) return floatArrayOf(1f, 0f, (dx - sx).toFloat(), (dy - sy).toFloat())
        val a = num1 / den
        val b = num2 / den
        val tx = dx - (a * sx - b * sy)
        val ty = dy - (b * sx + a * sy)
        return floatArrayOf(a.toFloat(), b.toFloat(), tx.toFloat(), ty.toFloat())
    }

    /** [ARCFACE] scaled to a [size] square crop. */
    fun template(size: Int): FloatArray = FloatArray(10) { ARCFACE[it] * size / 112f }
}
