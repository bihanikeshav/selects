package app.selects.mobile.ml

import kotlin.math.exp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartTagsTest {
    private fun unit(vararg v: Float) = SmartsStore.unit(v)

    @Test
    fun probabilityIsSigmoidOfScaledCosinePlusBiasAndShift() {
        val cos = 0.12f
        val expected = 1 / (1 + exp(-(112.6689 * cos - 16.771725 + 5.5)))
        assertEquals(expected.toFloat(), SmartTags.probability(cos, 5.5f), 1e-5f)
        assertEquals(0.5f, SmartTags.probability(0f, 0f, scale = 10f, bias = 0f), 0f)
        assertEquals(0.5f, SmartTags.sigmoid(0f), 0f)
        assertTrue(SmartTags.sigmoid(20f) > 0.999f)
    }

    @Test
    fun ensembleTakesTheBestMatchingPrompt() {
        val image = unit(1f, 0f, 0f)
        val far = unit(0f, 1f, 0f)
        val near = unit(1f, 1f, 0f) // cos 0.707
        val p = SmartTags.probability(image, listOf(far, near), 0f)
        assertEquals(SmartTags.probability(0.70710677f, 0f), p, 1e-6f)
        assertEquals(p, SmartTags.probability(image, listOf(near, far), 0f), 0f)
        assertEquals(0f, SmartTags.probability(image, emptyList(), 0f), 0f)
    }

    @Test
    fun tagsCoverEverySpecWithItsShift() {
        val specs = listOf(TagSpec("a", listOf("x"), 0f), TagSpec("b", listOf("y", "z"), 3f))
        val image = unit(1f, 0f)
        val prompts = mapOf("a" to listOf(unit(1f, 0f)), "b" to listOf(unit(0f, 1f), unit(1f, 0f)))
        val tags = SmartTags.tags(image, prompts, specs)
        assertEquals(setOf("a", "b"), tags.keys)
        assertEquals(SmartTags.probability(1f, 0f), tags.getValue("a"), 1e-6f)
        assertEquals(SmartTags.probability(1f, 3f), tags.getValue("b"), 1e-6f)
    }

    @Test
    fun shippedSpecsAreComplete() {
        val keys = listOf(
            "people", "selfie", "group", "landscape", "city", "food", "document", "screen", "animal", "night", "detail",
            "receipt", "ticket", "menu", "sign", "qr", "map", "idcard", "whiteboard",
            "greeting", "meme", "poster", "chatshot", "payment", "accidental",
            "longexposure", "panning", "silhouette", "bokeh", "macro", "product", "pet", "art",
        )
        assertEquals(keys, SmartTags.KEYS)
        SmartTags.SPECS.forEach { assertTrue(it.key, it.prompts.size >= 3) }
        SmartTags.SPECS.drop(11).forEach { assertTrue(it.key, it.prompts.size <= 6) }
        val exclusive = SmartTags.SPECS.filter { it.exclusive }.map { it.key }
        assertEquals(keys.subList(11, 25), exclusive)
    }

    @Test
    fun exclusiveTagsKeepOnlyTheStrongestOn() {
        val image = unit(1f, 0f)
        val near = unit(1f, 0f) // cos 1
        val mid = unit(1f, 1f) // cos 0.707
        // Shifts that put every tag on by itself: logits 96 (a), 63 (b, c).
        val specs = listOf(
            TagSpec("a", listOf("x"), 0f, exclusive = true),
            TagSpec("b", listOf("y"), 0f, exclusive = true),
            TagSpec("c", listOf("z"), 0f),
        )
        val prompts = mapOf("a" to listOf(near), "b" to listOf(mid), "c" to listOf(mid))
        val tags = SmartTags.tags(image, prompts, specs)
        assertEquals(SmartTags.probability(1f, 0f), tags.getValue("a"), 1e-6f)
        val za = SmartTags.LOGIT_SCALE * 1f + SmartTags.LOGIT_BIAS
        val zb = SmartTags.LOGIT_SCALE * 0.70710677f + SmartTags.LOGIT_BIAS
        assertEquals(SmartTags.sigmoid(zb - za), tags.getValue("b"), 1e-6f)
        assertTrue(tags.getValue("b") < 0.5f)
        // Not exclusive: untouched.
        assertEquals(SmartTags.probability(0.70710677f, 0f), tags.getValue("c"), 1e-6f)
        // When no exclusive tag is on, nothing changes.
        val off = listOf(TagSpec("a", listOf("x"), -200f, exclusive = true), TagSpec("b", listOf("y"), -150f, exclusive = true))
        val quiet = SmartTags.tags(image, prompts, off)
        assertEquals(SmartTags.probability(1f, -200f), quiet.getValue("a"), 1e-9f)
        assertEquals(SmartTags.probability(0.70710677f, -150f), quiet.getValue("b"), 1e-9f)
        // A tag without prompts is 0.
        assertEquals(0f, SmartTags.tags(image, emptyMap(), specs).getValue("a"), 0f)
    }

    @Test
    fun keyChangesWithPromptsAndTextModel() {
        val specs = listOf(TagSpec("a", listOf("x"), 1f))
        val base = SmartTags.key("v1", specs)
        assertEquals(base, SmartTags.key("v1", specs))
        assertNotEquals(base, SmartTags.key("v2", specs))
        assertNotEquals(base, SmartTags.key("v1", listOf(TagSpec("a", listOf("x2"), 1f))))
        assertNotEquals(base, SmartTags.key("v1", listOf(TagSpec("a", listOf("x"), 1.5f))))
        assertNotEquals(base, SmartTags.key("v1", listOf(TagSpec("a", listOf("x"), 1f, exclusive = true))))
    }

    @Test
    fun tagJsonRoundTrip() {
        val tags = mapOf("people" to 0.9312f, "document" to 0.0004f, "screen" to 1f)
        val json = SmartsStore.encodeTags(tags)
        assertEquals("{\"people\":0.931,\"document\":0,\"screen\":1}", json)
        assertEquals(mapOf("people" to 0.931f, "document" to 0f, "screen" to 1f), SmartsStore.decodeTags(json))
        assertEquals(emptyMap<String, Float>(), SmartsStore.decodeTags("{}"))
    }
}
