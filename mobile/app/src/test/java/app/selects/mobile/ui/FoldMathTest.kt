package app.selects.mobile.ui

import androidx.compose.ui.geometry.Rect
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
    fun aShortFoldRunsEvenlyAndEveryFoldEnds() {
        for (n in 1..4) for (s in 0..20) assertEquals(1 - s / 20f, FoldMath.folding(s / 20f, n), 1e-6f)
        for (n in listOf(5, 8, 10, 40)) {
            assertEquals(1f, FoldMath.folding(0f, n), 1e-4f)
            assertEquals(0f, FoldMath.folding(1f, n), 1e-3f)
            for (s in 1..200) assertTrue(FoldMath.folding(s / 200f, n) <= FoldMath.folding((s - 1) / 200f, n) + 1e-5f)
        }
    }

    /** The speed of the page in dp a second, at its fastest, over a screen with 730 dp below the journey's top. */
    @Test
    fun aLongFoldDoesNotRush() {
        fun fastest(n: Int): Float {
            val opened = minOf(80f + n * 72 + 56, 730f)
            fun page(ms: Int) = FoldMath.height(200f, opened, FoldMath.folding(ms / FoldMath.FOLD_MS.toFloat(), n))
            return (8..FoldMath.FOLD_MS step 8).maxOf { (page(it - 8) - page(it)) * 125 }
        }
        for (n in listOf(6, 8, 10, 15, 30)) assertTrue("$n cities: ${fastest(n)}", fastest(n) < 1500f)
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

    /** In dp, as on a 400 dp wide phone: a card, a header, rows and the line about the whole trip. */
    @Test
    fun noPhotoLandsOnTheTripBelow() {
        val card = Rect(20f, 4f, 380f, 184f)
        val header = 80f
        val row = 72f
        for (n in listOf(1, 2, 5, 6, 8, 10, 12, 15, 20, 40)) {
            val opened = header + n * row + 56f
            for (step in 0..400) {
                val t = step / 400f
                for (i in 0 until n) {
                    val top = header + i * row + 6f
                    val x = FoldMath.own(t, i, n)
                    val r = FoldMath.travel(card.translate(0f, FoldMath.start(i) * row), Rect(52f, top, 136f, top + 60f), x, 20f)
                    if (FoldMath.burst(x) > 1f) assertTrue("$n cities, photo $i at $t", r.bottom <= FoldMath.height(200f, opened, t) && r.top - top < 20f)
                }
            }
        }
    }
}
