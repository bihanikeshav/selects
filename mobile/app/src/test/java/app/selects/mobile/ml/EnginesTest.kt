package app.selects.mobile.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnginesTest {
    private val long = FloatArray(768) { (it % 7 - 3) / 60f }

    @Test
    fun nonsenseIsNotAnAnswer() {
        assertTrue(Engines.agree(long, long))
        assertTrue("half precision costs a little", Engines.agree(FloatArray(768) { long[it] + 0.002f }, long))
        assertFalse(Engines.agree(FloatArray(768) { Float.NaN }, long))
        assertFalse(Engines.agree(FloatArray(768) { -long[it] }, long))
        assertFalse(Engines.agree(FloatArray(768), long))
        assertFalse("right direction, half the size", Engines.agree(FloatArray(768) { long[it] / 2 }, long))
        assertFalse(Engines.agree(FloatArray(5), long))
    }

    @Test
    fun aShortAnswerIsComparedByValue() {
        assertTrue(Engines.agree(floatArrayOf(0.80f), floatArrayOf(0.82f)))
        assertFalse("same direction, other score", Engines.agree(floatArrayOf(0.4f), floatArrayOf(0.82f)))
        assertFalse(Engines.agree(floatArrayOf(Float.NaN), floatArrayOf(0.82f)))
    }

    @Test
    fun theTestPictureHasSomethingInEveryColour() {
        val p = Engines.pattern(32, 16)
        assertEquals(3 * 32 * 16, p.size)
        assertTrue(p.all { it in 0f..1f })
        for (c in 0..2) assertTrue(p.toList().subList(c * 512, c * 512 + 512).distinct().size > 1)
    }
}
