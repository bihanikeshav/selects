package app.selects.mobile.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FoldMathTest {
    @Test
    fun everyPhotoStartsInTheCardAndEndsInItsRow() {
        for (n in listOf(1, 2, 5, 30)) for (i in 0 until n) {
            assertEquals(0f, FoldMath.burst(FoldMath.own(0f, i, n)), 1e-4f)
            assertEquals(1f, FoldMath.burst(FoldMath.own(1f, i, n)), 1e-4f)
            assertEquals(0f, FoldMath.swing(FoldMath.own(1f, i, n)), 1e-4f)
        }
        assertTrue("a little too far on the way", (0..100).maxOf { FoldMath.burst(it / 100f) } in 1.01f..1.15f)
        assertTrue("one after the other", FoldMath.own(0.3f, 0, 5) > FoldMath.own(0.3f, 4, 5))
    }

    @Test
    fun theCardIsFullWhateverItHolds() {
        for (n in 1..3) {
            val slots = FoldMath.slots(n, 1000f, 500f, 4f)
            assertEquals(n, slots.size)
            assertEquals(0f, slots.minOf { it.left }, 0f)
            assertEquals(1000f, slots.maxOf { it.right }, 0.01f)
            assertEquals(500f, slots.maxOf { it.bottom }, 0.01f)
            for (a in slots) for (b in slots) if (a !== b) assertTrue(!a.overlaps(b))
        }
    }
}
