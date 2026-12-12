package app.selects.mobile.faces

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Model inputs cut from a preview bitmap. All outputs are RGB 0..1, channels first. */
object FaceCrops {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    /**
     * The detector's square input: [bitmap] scaled so its longer side is [size], placed at the
     * top-left, the rest black. Returns the input and the scale used.
     */
    fun detectorInput(bitmap: Bitmap, size: Int): Pair<FloatArray, Float> {
        val scale = size.toFloat() / max(bitmap.width, bitmap.height)
        val w = max(1, (bitmap.width * scale).roundToInt()).coerceAtMost(size)
        val h = max(1, (bitmap.height * scale).roundToInt()).coerceAtMost(size)
        val scaled = if (w == bitmap.width && h == bitmap.height) bitmap else Bitmap.createScaledBitmap(bitmap, w, h, true)
        val argb = IntArray(w * h)
        scaled.getPixels(argb, 0, w, 0, 0, w, h)
        if (scaled !== bitmap) scaled.recycle()
        val plane = size * size
        val out = FloatArray(3 * plane)
        for (y in 0 until h) {
            val row = y * size
            for (x in 0 until w) {
                val p = argb[y * w + x]
                out[row + x] = ((p shr 16) and 255) / 255f
                out[plane + row + x] = ((p shr 8) and 255) / 255f
                out[2 * plane + row + x] = (p and 255) / 255f
            }
        }
        return out to scale
    }

    /** A face warped so its eyes, nose and mouth land on the ArcFace template, as a [size] square. */
    fun aligned(bitmap: Bitmap, face: Detection, size: Int): FloatArray {
        val (a, b, tx, ty) = FaceGeometry.similarity(face.points, FaceGeometry.template(size)).toList()
        return warp(bitmap, floatArrayOf(a, -b, tx, b, a, ty), size)
    }

    /** A square around the detector's box, [scale] times its longer side, as a [size] square. */
    fun square(bitmap: Bitmap, face: Detection, size: Int, scale: Float = 1f): FloatArray {
        val side = max(face.width, face.height) * scale
        val k = size / side
        val cx = (face.left + face.right) / 2
        val cy = (face.top + face.bottom) / 2
        return warp(bitmap, floatArrayOf(k, 0f, size / 2f - cx * k, 0f, k, size / 2f - cy * k), size)
    }

    /**
     * Draws [bitmap] through the affine map m (x' = m0 x + m1 y + m2, y' = m3 x + m4 y + m5) into a
     * [size] square. When the map shrinks by more than half, the needed region is first reduced by
     * halving, so small outputs of big faces do not alias.
     */
    fun warp(bitmap: Bitmap, m: FloatArray, size: Int): FloatArray {
        var t = m
        var source = bitmap
        val zoom = sqrt(m[0] * m[0] + m[3] * m[3])
        if (zoom < 0.5f) {
            // Source rectangle that maps onto the output square (inverse of the affine map).
            val det = m[0] * m[4] - m[1] * m[3]
            val xs = FloatArray(4)
            val ys = FloatArray(4)
            listOf(0f to 0f, size.toFloat() to 0f, 0f to size.toFloat(), size.toFloat() to size.toFloat()).forEachIndexed { i, (u, v) ->
                val du = u - m[2]
                val dv = v - m[5]
                xs[i] = (m[4] * du - m[1] * dv) / det
                ys[i] = (-m[3] * du + m[0] * dv) / det
            }
            val left = floor(xs.min()).toInt().coerceIn(0, bitmap.width - 1)
            val top = floor(ys.min()).toInt().coerceIn(0, bitmap.height - 1)
            val right = ceil(xs.max()).toInt().coerceIn(left + 1, bitmap.width)
            val bottom = ceil(ys.max()).toInt().coerceIn(top + 1, bitmap.height)
            var factor = 1f
            while (zoom / factor < 0.5f) factor /= 2f
            val w = max(1, ((right - left) * factor).roundToInt())
            val h = max(1, ((bottom - top) * factor).roundToInt())
            val region = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
            source = halve(region, w, h)
            if (region !== bitmap && region !== source) region.recycle()
            val fx = (right - left).toFloat() / w
            val fy = (bottom - top).toFloat() / h
            // Original x = u * fx + left.
            t = floatArrayOf(
                m[0] * fx, m[1] * fy, m[0] * left + m[1] * top + m[2],
                m[3] * fx, m[4] * fy, m[3] * left + m[4] * top + m[5],
            )
        }
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val matrix = Matrix().apply { setValues(floatArrayOf(t[0], t[1], t[2], t[3], t[4], t[5], 0f, 0f, 1f)) }
        Canvas(out).apply {
            drawColor(Color.BLACK)
            drawBitmap(source, matrix, paint)
        }
        if (source !== bitmap) source.recycle()
        return pixels(out).also { out.recycle() }
    }

    /** Reduces in steps of at most half, which bilinear filtering handles without aliasing. */
    private fun halve(src: Bitmap, w: Int, h: Int): Bitmap {
        var current = src
        while (current.width / 2 >= w && current.height / 2 >= h && current.width > 1 && current.height > 1) {
            val next = Bitmap.createScaledBitmap(current, max(1, current.width / 2), max(1, current.height / 2), true)
            if (current !== src) current.recycle()
            current = next
        }
        if (current.width == w && current.height == h) return current
        val last = Bitmap.createScaledBitmap(current, w, h, true)
        if (current !== src && current !== last) current.recycle()
        return last
    }

    fun pixels(bitmap: Bitmap): FloatArray {
        val w = bitmap.width
        val h = bitmap.height
        val argb = IntArray(w * h)
        bitmap.getPixels(argb, 0, w, 0, 0, w, h)
        val plane = w * h
        val out = FloatArray(3 * plane)
        for (i in argb.indices) {
            val p = argb[i]
            out[i] = ((p shr 16) and 255) / 255f
            out[plane + i] = ((p shr 8) and 255) / 255f
            out[2 * plane + i] = (p and 255) / 255f
        }
        return out
    }
}
