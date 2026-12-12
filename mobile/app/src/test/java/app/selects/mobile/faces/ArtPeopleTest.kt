package app.selects.mobile.faces

import app.selects.mobile.ml.SmartTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtPeopleTest {
    @Test
    fun flagsAStatueAndLeavesARealPersonBesideIt() {
        val statue = listOf(0.97f, 0.9f, 0.4f, 0.85f)
        // The owner, 200 photos, two of them posing next to that statue.
        val owner = List(198) { 0.01f } + listOf(0.95f, 0.9f)
        val found = ArtPeople.detect(mapOf(1L to statue, 2L to owner))
        assertEquals(listOf(1L), found.map { it.personId })
        assertEquals(4, found[0].photos)
        assertEquals(3, found[0].tagged)
        assertEquals((0.97f + 0.9f + 0.4f + 0.85f) / 4, found[0].score, 1e-5f)
    }

    @Test
    fun oneStrongPhotoDoesNotCarryASmallRealPerson() {
        // Three photos, one of them under a monument: mean 0.36 but median 0.05.
        assertNull(ArtPeople.score(3L, listOf(0.98f, 0.05f, 0.05f)))
    }

    @Test
    fun needsEnoughPhotos() {
        assertNull(ArtPeople.score(4L, listOf(0.99f, 0.99f)))
        assertTrue(ArtPeople.score(4L, listOf(0.99f, 0.99f, 0.99f)) != null)
    }

    @Test
    fun borderlineIdolGroupPasses() {
        // Like the temple idols on the phone: one photo on, two just under.
        val p = ArtPeople.score(5L, listOf(0.45f, 0.42f, 0.45f))
        assertTrue(p != null)
        assertEquals(0, p!!.tagged)
    }

    @Test
    fun ignoresNaNAndSortsSurestFirst() {
        val found = ArtPeople.detect(
            mapOf(
                1L to listOf(0.6f, 0.6f, 0.6f, Float.NaN),
                2L to listOf(0.9f, 0.95f, 0.99f),
                3L to listOf(0.1f, Float.NaN, 0.2f, 0.1f),
            ),
        )
        assertEquals(listOf(2L, 1L), found.map { it.personId })
        assertEquals(3, found[1].photos)
    }

    @Test
    fun artTagIsCalibratedAndNotExclusive() {
        val spec = SmartTags.SPECS.single { it.key == ArtPeople.TAG }
        assertFalse(spec.exclusive)
        assertTrue(spec.prompts.contains("a photo of a statue"))
        // A photo whose best art prompt sits at the boundary cosine is at p = 0.5.
        val cos = -(SmartTags.LOGIT_BIAS + spec.shift) / SmartTags.LOGIT_SCALE
        assertEquals(0.5f, SmartTags.probability(cos, spec.shift), 1e-3f)
    }
}
