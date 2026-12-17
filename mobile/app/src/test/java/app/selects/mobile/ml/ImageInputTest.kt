package app.selects.mobile.ml

import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class ImageInputTest {
    private val random = Random(11)

    private fun pixels(n: Int) = IntArray(n) { random.nextInt() }

    @Test
    fun planesMatchTheLoopTheyReplaced() {
        val w = 7
        val h = 5
        val argb = pixels(w * h)
        val plane = w * h
        val expected = FloatArray(3 * plane)
        for (i in argb.indices) {
            val p = argb[i]
            expected[i] = ((p shr 16) and 255) / 255f
            expected[plane + i] = ((p shr 8) and 255) / 255f
            expected[2 * plane + i] = (p and 255) / 255f
        }
        val out = FloatArray(3 * plane)
        ImageInput.planes(argb, w, h, out)
        assertArrayEquals(expected, out, 0f)
    }

    @Test
    fun paddedPlanesMatchTheDetectorsLoop() {
        val size = 9
        val w = 6
        val h = 4
        val argb = pixels(w * h)
        val plane = size * size
        val expected = FloatArray(3 * plane)
        for (y in 0 until h) {
            val row = y * size
            for (x in 0 until w) {
                val p = argb[y * w + x]
                expected[row + x] = ((p shr 16) and 255) / 255f
                expected[plane + row + x] = ((p shr 8) and 255) / 255f
                expected[2 * plane + row + x] = (p and 255) / 255f
            }
        }
        val out = FloatArray(3 * plane)
        ImageInput.planes(argb, w, h, out, plane = plane, stride = size)
        assertArrayEquals(expected, out, 0f)
    }
}
