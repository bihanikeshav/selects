package app.selects.mobile.faces

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceGeometryTest {
    @Test
    fun recoversASimilarityTransform() {
        // Rotate by 20 degrees, scale by 0.5, then move.
        val angle = Math.toRadians(20.0)
        val a = (0.5 * Math.cos(angle)).toFloat()
        val b = (0.5 * Math.sin(angle)).toFloat()
        val src = floatArrayOf(100f, 120f, 180f, 118f, 140f, 160f, 110f, 200f, 175f, 198f)
        val dst = FloatArray(10) { i ->
            val x = src[i - i % 2]
            val y = src[i - i % 2 + 1]
            if (i % 2 == 0) a * x - b * y + 7f else b * x + a * y - 3f
        }
        val t = FaceGeometry.similarity(src, dst)
        assertEquals(a, t[0], 1e-4f)
        assertEquals(b, t[1], 1e-4f)
        assertEquals(7f, t[2], 1e-3f)
        assertEquals(-3f, t[3], 1e-3f)
    }

    @Test
    fun decodesPeaksAndSuppressesOverlaps() {
        val cells = 8
        val plane = cells * cells
        val out = FloatArray(15 * plane)
        fun put(cx: Int, cy: Int, p: Float, half: Float) {
            val i = cy * cells + cx
            out[i] = p
            for (c in 1..4) out[c * plane + i] = half
            for (j in 0 until 5) {
                out[(5 + j) * plane + i] = j * 0.2f - 0.4f
                out[(10 + j) * plane + i] = 0f
            }
        }
        put(2, 2, 0.9f, 1f)
        put(3, 2, 0.7f, 1f) // Neighbour of a stronger peak: not a peak.
        put(6, 6, 0.6f, 0.5f)
        put(0, 7, 0.3f, 1f) // Below the threshold.
        val found = FaceGeometry.decode(out, cells, scale = 0.5f)
        assertEquals(2, found.size)
        val first = found[0]
        assertEquals(0.9f, first.score, 0f)
        // Cell (2,2), half-size 1 cell, stride 8, preview scale 0.5: 16 px per cell.
        assertEquals(16f, first.left, 1e-4f)
        assertEquals(48f, first.right, 1e-4f)
        assertEquals(32f + (-0.4f * 16f), first.points[0], 1e-4f)
        assertTrue(found[1].score < first.score)
    }

    @Test
    fun yawIsSmallForFrontalFaces() {
        val frontal = Detection(1f, 0f, 0f, 100f, 120f, floatArrayOf(30f, 50f, 70f, 50f, 50f, 75f, 35f, 95f, 65f, 95f))
        val turned = Detection(1f, 0f, 0f, 100f, 120f, floatArrayOf(40f, 50f, 60f, 50f, 75f, 75f, 50f, 95f, 68f, 95f))
        assertTrue(frontal.yaw < 0.1f)
        assertTrue(turned.yaw > 0.6f)
    }
}
