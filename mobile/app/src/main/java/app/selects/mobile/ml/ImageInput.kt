package app.selects.mobile.ml

import android.graphics.Bitmap
import app.selects.mobile.gallery.SmallCopy

/** Turns a thumbnail into what an image model expects: centre crop, RGB 0..1, in its layout. */
object ImageInput {
    /** [out] and [argb] are reused when given (right size), so a long run allocates nothing per photo. */
    fun pixels(source: Bitmap, input: InputSpec, out: FloatArray? = null, argb: IntArray? = null): FloatArray {
        val w = input.width
        val h = input.height
        val software = SmallCopy.software(source)
        val scale = maxOf(w.toFloat() / software.width, h.toFloat() / software.height)
        val scaled =
            if (input.fit == "squash") Bitmap.createScaledBitmap(software, w, h, true)
            else
                Bitmap.createScaledBitmap(
                    software,
                    maxOf(w, (software.width * scale).toInt()),
                    maxOf(h, (software.height * scale).toInt()),
                    true,
                )
        val argb = argb?.takeIf { it.size == w * h } ?: IntArray(w * h)
        scaled.getPixels(argb, 0, w, (scaled.width - w) / 2, (scaled.height - h) / 2, w, h)
        if (scaled !== software) scaled.recycle()
        if (software !== source) software.recycle()
        val out = out?.takeIf { it.size == 3 * w * h } ?: FloatArray(3 * w * h)
        if (input.layout == "nhwc")
            for (i in argb.indices) {
                val p = argb[i]
                out[i * 3] = ((p shr 16) and 255) / 255f
                out[i * 3 + 1] = ((p shr 8) and 255) / 255f
                out[i * 3 + 2] = (p and 255) / 255f
            }
        else planes(argb, w, h, out)
        return out
    }

    /**
     * [argb] ([w] x [h]) into [out] as RGB 0..1, channels first: each channel [plane] values on
     * from the last, each row [stride] on from the one above. Anything outside is left as it is.
     */
    fun planes(argb: IntArray, w: Int, h: Int, out: FloatArray, plane: Int = w * h, stride: Int = w) {
        for (y in 0 until h) {
            val row = y * stride
            for (x in 0 until w) {
                val p = argb[y * w + x]
                out[row + x] = ((p shr 16) and 255) / 255f
                out[plane + row + x] = ((p shr 8) and 255) / 255f
                out[2 * plane + row + x] = (p and 255) / 255f
            }
        }
    }
}
