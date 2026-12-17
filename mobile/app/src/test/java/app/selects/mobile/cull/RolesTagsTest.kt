package app.selects.mobile.cull

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** U, junk, art evidence, memory value and kinds from the zero-shot tags. */
class RolesTagsTest {
    private fun sig(vararg tags: Pair<String, Float>) = PhotoSignals(tags = mapOf(*tags))

    @Test
    fun utilityIsTheStrongestInformationOrJunkTag() {
        assertEquals(0.0, Roles.utility(null), 0.0)
        assertEquals(0.0, Roles.utility(sig()), 0.0)
        assertEquals(0.9, Roles.utility(sig("receipt" to 0.9f, "landscape" to 0.2f)), 1e-6)
        assertEquals(0.8, Roles.utility(sig("qr" to 0.3f, "whiteboard" to 0.8f)), 1e-6)
        assertEquals(0.7, Roles.utility(sig("meme" to 0.7f)), 1e-6)
        assertEquals(PhotoRole.UTILITY, Roles.role(sig("ticket" to 0.95f)))
        assertEquals(PhotoRole.UTILITY, Roles.role(sig("greeting" to 0.95f)))
    }

    @Test
    fun peopleDampInformationButNotJunk() {
        // Someone posing at a signboard is a memory.
        val posing = sig("sign" to 0.9f, "people" to 0.95f)
        assertEquals(0.9 * 0.05, Roles.utility(posing), 1e-6)
        assertTrue(Roles.utility(posing) < Roles.UTILITY_GATE)
        // A meme with a face in it is still junk.
        assertEquals(0.9, Roles.utility(sig("meme" to 0.9f, "people" to 0.95f)), 1e-6)
    }

    @Test
    fun junkAndArtEvidence() {
        assertEquals(0.0, Roles.junk(sig("receipt" to 0.9f)), 0.0)
        assertEquals(0.6, Roles.junk(sig("chatshot" to 0.6f, "payment" to 0.1f)), 1e-6)
        assertEquals(0.0, Roles.art(null), 0.0)
        assertEquals(0.8, Roles.art(sig("silhouette" to 0.8f, "bokeh" to 0.3f, "night" to 0.9f)), 1e-6)
    }

    @Test
    fun memoryValueIsMemoryMinusUtility() {
        assertNull(Roles.memoryValue(sig()))
        // A view with a sign in it is not a document: information in a view counts half.
        assertEquals(0.9 - 0.2 * 0.5, Roles.memoryValue(sig("landscape" to 0.9f, "document" to 0.2f))!!, 1e-6)
        assertEquals(0.8 - 0.9, Roles.memoryValue(sig("pet" to 0.8f, "meme" to 0.9f))!!, 1e-6)
    }

    @Test
    fun kindsFromTags() {
        val macro = sig("macro" to 0.9f, "landscape" to 0.6f)
        assertEquals(PhotoRole.DETAIL, Roles.role(macro))
        assertEquals("detail", Roles.kind(Roles.role(macro), macro))
        val product = sig("product" to 0.8f)
        assertEquals(PhotoRole.DETAIL, Roles.role(product))
        val pet = sig("pet" to 0.9f)
        assertEquals(PhotoRole.SCENE, Roles.role(pet))
        assertEquals("animal", Roles.kind(PhotoRole.SCENE, pet))
        val yakInValley = sig("animal" to 0.9f, "landscape" to 0.9f)
        assertEquals("scene", Roles.kind(Roles.role(yakInValley), yakInValley))
    }
}
