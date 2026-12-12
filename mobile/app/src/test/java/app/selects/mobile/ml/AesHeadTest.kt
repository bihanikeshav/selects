package app.selects.mobile.ml

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Kotlin head matches the Python reference on 20 real photo embeddings. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AesHeadTest {
    @Test
    fun matchesGoldenVectors() {
        val head = javaClass.classLoader!!.getResourceAsStream("aes/aes_head.bin")!!.use(AesHead::read)
        val golden = JSONObject(javaClass.classLoader!!.getResourceAsStream("aes/golden_vectors.json")!!.bufferedReader().readText())
        val tolerance = golden.getDouble("tolerance_abs")
        val cases = golden.getJSONArray("cases")
        for (c in 0 until cases.length()) {
            val case = cases.getJSONObject(c)
            val e = case.getJSONArray("embedding")
            val embedding = FloatArray(e.length()) { e.getDouble(it).toFloat() }
            val named = case.getJSONObject("named")
            val got = head.score(embedding)
            assertEquals(named.getDouble("aesthetic"), got.aesthetic.toDouble(), tolerance)
            assertEquals(named.getDouble("composition"), got.composition.toDouble(), tolerance)
            assertEquals(named.getDouble("quality"), got.quality.toDouble(), tolerance)
        }
    }

    @Test
    fun isFast() {
        val head = javaClass.classLoader!!.getResourceAsStream("aes/aes_head.bin")!!.use(AesHead::read)
        val e = FloatArray(768) { ((it * 37) % 100 - 50) / 500f }
        repeat(50) { head.score(e) }
        val start = System.nanoTime()
        repeat(2000) { head.score(e) }
        val perPhoto = (System.nanoTime() - start) / 2000 / 1000.0
        assertTrue("took $perPhoto us per photo", perPhoto < 2000)
    }
}
