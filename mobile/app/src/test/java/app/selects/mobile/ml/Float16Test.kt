package app.selects.mobile.ml

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Float16Test {
    @Test
    fun exactValuesSurvive() {
        for (v in floatArrayOf(0f, 1f, -2f, 0.5f, 65504f, -0.25f, 1024f, 6.1035156e-5f, 5.9604645e-8f)) {
            assertEquals(v, Float16.toFloat(Float16.toHalf(v)), 0f)
        }
        assertEquals(0x3c00.toShort(), Float16.toHalf(1f))
        assertEquals(0xc000.toShort(), Float16.toHalf(-2f))
        assertEquals(0x7bff.toShort(), Float16.toHalf(65504f))
        assertEquals(0x0001.toShort(), Float16.toHalf(5.9604645e-8f)) // Smallest subnormal.
    }

    @Test
    fun overflowAndSpecials() {
        assertEquals(Float.POSITIVE_INFINITY, Float16.toFloat(Float16.toHalf(1e6f)))
        assertEquals(Float.NEGATIVE_INFINITY, Float16.toFloat(Float16.toHalf(Float.NEGATIVE_INFINITY)))
        assertTrue(Float16.toFloat(Float16.toHalf(Float.NaN)).isNaN())
        assertEquals(0f, Float16.toFloat(Float16.toHalf(1e-10f)), 0f)
    }

    @Test
    fun roundsToNearestEven() {
        // 1 + 2^-11 is halfway between 1 and the next half (1 + 2^-10): ties go to even (1).
        assertEquals(1f, Float16.toFloat(Float16.toHalf(1f + 1f / 2048)), 0f)
        // 1 + 3 * 2^-11 is halfway between 1 + 2^-10 (odd) and 1 + 2^-9 (even).
        assertEquals(1f + 1f / 512, Float16.toFloat(Float16.toHalf(1f + 3f / 2048)), 0f)
    }

    @Test
    fun embeddingRoundTripKeepsCosine() {
        val random = Random(3)
        val v = SmartsStore.unit(FloatArray(768) { random.nextFloat() * 2 - 1 })
        val bytes = Float16.pack(v)
        assertEquals(1536, bytes.size)
        val back = SmartsStore.unit(Float16.unpack(bytes))
        var cos = 0.0
        for (i in v.indices) {
            assertTrue(abs(v[i] - back[i]) < 1e-4f)
            cos += v[i] * back[i]
        }
        assertTrue(cos > 0.99999)
    }

    @Test
    fun relativeErrorIsBoundedAcrossTheRange() {
        val random = Random(11)
        val scales = floatArrayOf(1e-3f, 1f, 100f, 60000f)
        repeat(20_000) {
            val v = (random.nextFloat() * 2 - 1) * scales[random.nextInt(scales.size)]
            val back = Float16.toFloat(Float16.toHalf(v))
            if (abs(v) > 6.2e-5f) assertTrue("$v -> $back", abs(back - v) <= abs(v) / 2048 * 1.0001f)
        }
    }
}
