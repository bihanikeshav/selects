package app.selects.mobile.ml

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/**
 * Golden test against reference_tokenizer.py. Fixtures in siglip_tokenizer_golden.tsv were
 * produced by the Python reference over the compact tokenizer_trimmed.json (copied here as
 * siglip_tokenizer.json).
 */
class SiglipTokenizerTest {
    companion object {
        private lateinit var json: String
        private lateinit var tok: SiglipTokenizer
        private lateinit var golden: List<Pair<String, IntArray>>
        private var firstParseMs = 0.0

        private fun resource(name: String): String =
            SiglipTokenizerTest::class.java.classLoader!!.getResourceAsStream(name)!!
                .use { it.readBytes().toString(Charsets.UTF_8) }

        private fun unescape(s: String): String {
            val sb = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i++]
                if (c != '\\') { sb.append(c); continue }
                when (val e = s[i++]) {
                    't' -> sb.append('\t'); 'n' -> sb.append('\n'); 'r' -> sb.append('\r')
                    '\\' -> sb.append('\\')
                    else -> error("bad escape \\$e")
                }
            }
            return sb.toString()
        }

        @BeforeClass @JvmStatic
        fun load() {
            json = resource("siglip_tokenizer.json")
            val t0 = System.nanoTime()
            tok = SiglipTokenizer(json)
            firstParseMs = (System.nanoTime() - t0) / 1e6
            golden = resource("siglip_tokenizer_golden.tsv").split('\n')
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .map { line ->
                    val tab = line.indexOf('\t')
                    unescape(line.substring(0, tab)) to
                        line.substring(tab + 1).split(' ').map { it.toInt() }.toIntArray()
                }
        }
    }

    @Test
    fun matchesPythonReference() {
        assertTrue("golden set too small: ${golden.size}", golden.size > 600)
        val failures = ArrayList<String>()
        for ((text, want) in golden) {
            assertEquals(64, want.size)
            val got = tok.encode(text)
            if (!got.contentEquals(want)) {
                failures += "${text.take(60)}\n  want ${want.joinToString(" ")}\n  got  ${got.joinToString(" ")}"
            }
        }
        println("SiglipTokenizer golden: ${golden.size - failures.size}/${golden.size} exact")
        assertTrue("${failures.size} mismatches:\n" + failures.take(20).joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun knownQueries() {
        val beach = IntArray(64)
        intArrayOf(42875, 696, 573, 7836, 1).copyInto(beach)
        assertArrayEquals(beach, tok.encode("sunset at the beach"))
        assertArrayEquals(beach, tok.encode("Sunset At The BEACH"))
        val empty = IntArray(64).also { it[0] = 1 }
        assertArrayEquals(empty, tok.encode(""))
        val long = tok.encode("word ".repeat(200))
        assertEquals(64, long.size)
        assertEquals(1, long[63])
    }

    @Test
    fun parseAndEncodeAreFast() {
        // Warm parse (JIT'd); the first parse is reported too. A phone is ~3-5x slower than a desktop JVM.
        var best = Double.MAX_VALUE
        repeat(3) {
            val t0 = System.nanoTime()
            SiglipTokenizer(json)
            best = minOf(best, (System.nanoTime() - t0) / 1e6)
        }
        val texts = golden.map { it.first }
        repeat(5) { for (t in texts) tok.encode(t) } // warm-up
        val rounds = 20
        val t0 = System.nanoTime()
        repeat(rounds) { for (t in texts) tok.encode(t) }
        val perEncodeUs = (System.nanoTime() - t0) / 1e3 / (rounds * texts.size)
        val shortTexts = texts.filter { it.length <= 40 }
        val t1 = System.nanoTime()
        repeat(rounds) { for (t in shortTexts) tok.encode(t) }
        val perShortUs = (System.nanoTime() - t1) / 1e3 / (rounds * shortTexts.size)
        println(
            "SiglipTokenizer timing: first parse %.1f ms, warm parse %.1f ms, encode mean %.1f us (all %d), %.1f us (<=40 chars, %d)"
                .format(firstParseMs, best, perEncodeUs, texts.size, perShortUs, shortTexts.size)
        )
        assertTrue("warm parse too slow: $best ms", best < 300)
        assertTrue("encode too slow: $perEncodeUs us", perEncodeUs < 200)
        assertTrue("short encode too slow: $perShortUs us", perShortUs < 100)
    }
}
