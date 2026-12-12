package app.selects.mobile.ml

import java.util.Random
import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoSearchTest {
    private val dim = 768

    private fun axis(i: Int) = FloatArray(dim).also { it[i] = 1f }

    /**
     * A unit vector whose cosine with axis [toward] is [cos]. The rest is spread over dims 300..699,
     * as in real embeddings, so packing to bytes keeps the cosine nearly exact.
     */
    private fun photo(cos: Float, toward: Int = 0): FloatArray =
        FloatArray(dim).also {
            it[toward] = cos
            val rest = sqrt(1 - cos * cos) / 20f
            for (i in 300 until 700) it[i] = if (i % 2 == 0) rest else -rest
        }

    /** The cosine that gives logit [z] with SigLIP 2's scale and bias. */
    private fun cosFor(z: Float) = (z - SmartTags.LOGIT_BIAS) / SmartTags.LOGIT_SCALE

    private fun index(vararg rows: Pair<Long, FloatArray>) = PhotoIndex.of(rows.toMap(), dim)

    @Test
    fun packedCosinesStayCloseToFloat() {
        val r = Random(7)
        fun rnd() = SmartsStore.unit(FloatArray(dim) { r.nextGaussian().toFloat() })
        val photos = (1L..50L).associateWith { rnd() }
        val idx = PhotoIndex.of(photos, dim)
        val q = rnd()
        photos.forEach { (id, v) -> assertEquals(SmartTags.dot(v, q), idx.cosine(id, q)!!, 0.003f) }
        assertNull(idx.cosine(999L, q))
    }

    @Test
    fun builderGrowsPastItsCapacity() {
        val b = PhotoIndex.Builder(dim, 2)
        (1L..9L).forEach { b.add(it, axis(it.toInt())) }
        b.add(10L, FloatArray(3)) // wrong size is skipped
        val idx = b.build()
        assertEquals(9, idx.size)
        assertEquals(1f, idx.cosine(5L, axis(5))!!, 0.01f)
    }

    @Test
    fun onlyPhotosAboveTheFloorAreReturnedBestFirst() {
        val idx =
            index(
                1L to photo(cosFor(-1f)),
                2L to photo(cosFor(-4.5f)),
                3L to photo(cosFor(-5.5f)),
                4L to photo(cosFor(-12f)),
                5L to photo(cosFor(-3f)),
            )
        val hits = PhotoSearch.rank(idx, listOf(Probe(axis(0))))
        assertEquals(listOf(1L, 5L, 2L), hits.map { it.id })
        assertEquals(-1f, hits.first().score, 0.15f)
    }

    @Test
    fun strongMatchesRaiseTheFloor() {
        // Best at +2: the cut moves to -3, so the -4 photo is left out.
        val idx = index(1L to photo(cosFor(2f)), 2L to photo(cosFor(-2.5f)), 3L to photo(cosFor(-4f)))
        assertEquals(listOf(1L, 2L), PhotoSearch.rank(idx, listOf(Probe(axis(0)))).map { it.id })
    }

    @Test
    fun nothingAboveTheFloorFindsNothing() {
        val idx = index(1L to photo(cosFor(-6f)), 2L to photo(cosFor(-9f)))
        assertTrue(PhotoSearch.rank(idx, listOf(Probe(axis(0)))).isEmpty())
        assertTrue(PhotoSearch.rank(idx, emptyList()).isEmpty())
        assertTrue(PhotoSearch.rank(PhotoIndex.of(emptyMap(), dim), listOf(Probe(axis(0)))).isEmpty())
    }

    @Test
    fun resultsAreCapped() {
        val rows = (1L..50L).associateWith { photo(cosFor(-1f - it / 100f)) }
        val hits = PhotoSearch.rank(PhotoIndex.of(rows, dim), listOf(Probe(axis(0))), limit = 10)
        assertEquals((1L..10L).toList(), hits.map { it.id })
    }

    @Test
    fun withinLimitsTheSearchToAPersonOrPlace() {
        val idx = index(1L to photo(cosFor(1f)), 2L to photo(cosFor(-3f)), 3L to photo(cosFor(-4f)))
        // Photo 1 is outside, so the best inside is -3 and the -4 photo is still in.
        assertEquals(listOf(2L, 3L), PhotoSearch.rank(idx, listOf(Probe(axis(0))), within = listOf(2L, 3L, 77L)).map { it.id })
        assertTrue(PhotoSearch.rank(idx, listOf(Probe(axis(0))), within = listOf(77L)).isEmpty())
    }

    @Test
    fun bestProbeCountsAndOffsetsShiftScores() {
        // Photo 2 only matches the second probe, which a tag offset lifts above the floor.
        val idx = index(1L to photo(cosFor(-2f), toward = 0), 2L to photo(cosFor(-7f), toward = 10))
        val plain = PhotoSearch.rank(idx, listOf(Probe(axis(0)), Probe(axis(10))))
        assertEquals(listOf(1L), plain.map { it.id })
        val boosted = PhotoSearch.rank(idx, listOf(Probe(axis(0)), Probe(axis(10), offset = 4f)))
        assertEquals(listOf(1L, 2L), boosted.map { it.id })
        assertEquals(-3f, boosted[1].score, 0.15f)
    }

    @Test
    fun tagOffsetPutsTheTagBoundaryOnTheFloor() {
        // A tag is on at raw logit + shift = 0; that photo should land exactly on the floor.
        val shift = 5f
        val idx = index(1L to photo(cosFor(-shift)))
        val hit = PhotoSearch.rank(idx, listOf(Probe(axis(0), PhotoSearch.tagOffset(shift))), floor = PhotoSearch.FLOOR - 0.2f).single()
        assertEquals(PhotoSearch.FLOOR, hit.score, 0.15f)
    }

    @Test
    fun averageIsUnitLength() {
        val v = PhotoSearch.average(listOf(axis(0), axis(1)))
        assertEquals(1f, sqrt(SmartTags.dot(v, v)), 1e-5f)
        assertEquals(v[0], v[1], 1e-6f)
        assertTrue(abs(v[0] - 0.7071f) < 1e-3f)
    }

    @Test
    fun textsAddThePhotoTemplateOnce() {
        assertEquals(listOf("sunset", "a photo of sunset"), PhotoSearch.texts(" sunset "))
        assertEquals(listOf("a photo of a dog"), PhotoSearch.texts("a photo of a dog"))
        assertTrue(PhotoSearch.texts("  ").isEmpty())
    }

    @Test
    fun tagWordsMapToTagKeys() {
        assertEquals("food", PhotoSearch.tagFor("Food"))
        assertEquals("selfie", PhotoSearch.tagFor("selfies"))
        assertEquals("screen", PhotoSearch.tagFor("screenshots"))
        assertEquals("qr", PhotoSearch.tagFor("QR code"))
        assertEquals("pet", PhotoSearch.tagFor("pets"))
        assertNull(PhotoSearch.tagFor("dog"))
        assertNull(PhotoSearch.tagFor("temple at night"))
        assertNull(PhotoSearch.tagFor(""))
        assertTrue(SmartTags.SPECS.map { it.key }.containsAll(listOf("food", "selfie", "screen", "qr", "pet", "idcard", "longexposure")))
    }

    private val people = mapOf("asha" to setOf(1L), "asha rao" to setOf(1L), "ravi" to setOf(2L), "me" to setOf(9L))
    private val places = setOf("cairo", "new delhi", "delhi", "egypt")

    @Test
    fun personAndContent() {
        val q = PhotoSearch.parse("Asha beach", people, places)
        assertEquals(setOf(1L), q.people)
        assertEquals("beach", q.content)
        assertTrue(q.filtered)
    }

    @Test
    fun fullNamesAndLongerPlacesWin() {
        val q = PhotoSearch.parse("asha rao in new delhi at night", people, places)
        assertEquals(setOf(1L), q.people)
        assertEquals(setOf("new delhi"), q.places)
        assertEquals("night", q.content)
    }

    @Test
    fun fillerAloneIsNoContent() {
        val q = PhotoSearch.parse("photos of Ravi and me in Cairo", people, places)
        assertEquals(setOf(2L, 9L), q.people)
        assertEquals(setOf("cairo"), q.places)
        assertEquals("", q.content)
    }

    @Test
    fun partialWordsDoNotFilter() {
        val q = PhotoSearch.parse("as", people, places)
        assertTrue(q.people.isEmpty())
        assertEquals("as", q.content)
        val plain = PhotoSearch.parse("Pyramids at sunset!", people, places)
        assertTrue(!plain.filtered)
        assertEquals("pyramids at sunset", plain.content)
    }

    @Test
    fun nameKeysIncludeTheFirstName() {
        assertEquals(listOf("asha rao", "asha"), PhotoSearch.nameKeys("Asha Rao"))
        assertEquals(listOf("ravi"), PhotoSearch.nameKeys("Ravi"))
        assertTrue(PhotoSearch.nameKeys("  ").isEmpty())
    }
}
