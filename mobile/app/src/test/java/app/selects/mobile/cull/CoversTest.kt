package app.selects.mobile.cull

import app.selects.mobile.TripFixture.HOUR
import app.selects.mobile.TripFixture.photo
import app.selects.mobile.TripFixture.start
import app.selects.mobile.TripFixture.utc
import kotlin.math.tan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.selects.mobile.db.Photo
import app.selects.mobile.library.TripCull
import app.selects.mobile.TripFixture

class CoversTest {
    private val view = mapOf("landscape" to 0.9f)

    private fun best(vararg photos: Photo) = photos.map { Verdict(it, Pile.BEST, "") }

    private fun shot(id: Long, aspect: Double = 1.5) = photo(id, start + id * HOUR, aspect = aspect)

    @Test
    fun theStrongestPhotoLeadsNotTheEarliest() {
        val signals =
            mapOf(
                1L to PhotoSignals(quality = 0.5f, taste = 0.1f, comp = 0f, aes = 0f, tags = mapOf("detail" to 0.9f)),
                2L to PhotoSignals(quality = 0.6f, taste = 0.2f, comp = 1f, aes = 1f, tags = view),
                3L to PhotoSignals(quality = 0.55f, taste = 0.15f, comp = 0.5f, aes = 0.5f, tags = mapOf("food" to 0.9f)),
            )
        val cull = TripCull(best(shot(1), shot(2), shot(3)), signals)
        assertEquals(listOf(1L, 2L, 3L), cull.best.map { it.photo.id })
        assertEquals(2L, cull.covers.first().id)
        assertEquals(3, cull.covers.size)
    }

    @Test
    fun aViewFromTheWayLeadsOnlyATripWithNothingFine() {
        fun s(beauty: Float, vararg tags: Pair<String, Float>) = PhotoSignals(quality = 0.6f, aesthetic = beauty, tags = mapOf(*tags))
        val plane = shot(9)
        val errands = mapOf(1L to s(4.8f, "city" to 0.5f), 2L to s(5.0f), 9L to s(5.4f, "landscape" to 0.45f))
        val trip = TripCull(best(shot(1), shot(2)), errands, way = listOf(plane))
        assertEquals(9L, trip.covers.first().id)
        assertEquals("never in Best", listOf(1L, 2L), trip.strongest.map { it.photo.id }.sorted())
        assertNotEquals("a fine picture of its own", 9L, TripCull(trip.verdicts, errands + (2L to s(5.3f)), way = listOf(plane)).covers.first().id)
        assertNotEquals("an airport is not a view", 9L, TripCull(trip.verdicts, errands + (9L to s(5.4f)), way = listOf(plane)).covers.first().id)
    }

    @Test
    fun anArtisticBlurNeverLeads() {
        val signals =
            mapOf(
                1L to PhotoSignals(quality = 0.2f, taste = 0.9f, comp = 3f, aes = 3f, tags = view + ("longexposure" to 0.9f) + ("bokeh" to 0.8f)),
                2L to PhotoSignals(quality = 0.5f, taste = 0.1f, comp = 0f, aes = 0f, tags = emptyMap()),
            )
        assertEquals(2L, Covers.rank(best(shot(1), shot(2)), signals).first().id)
        // Nothing else to show: it still has a cover.
        assertEquals(1L, Covers.rank(best(shot(1)), signals).first().id)
    }

    @Test
    fun aLevelViewBeatsTheSameViewLeaning() {
        val s = PhotoSignals(quality = 0.6f, taste = 0.2f, comp = 1f, aes = 1f, tags = view)
        val photos = best(shot(1), shot(2))
        assertEquals(1L, Covers.rank(photos, mapOf(1L to s, 2L to s)).first().id)
        assertEquals(2L, Covers.rank(photos, mapOf(1L to s, 2L to s), mapOf(1L to 4.0, 2L to 0.3)).first().id)
    }

    @Test
    fun aPortraitWithClosedEyesGivesWay() {
        fun me(closed: Float) = PhotoSignals(quality = 0.6f, faces = 1, hasMe = true, faceList = listOf(FaceSig(1, true, 0.4f, 0.3f, 0.2f, 0.25f, closed, 250)))
        assertEquals(2L, Covers.rank(best(shot(1), shot(2)), mapOf(1L to me(0.95f), 2L to me(0.05f))).first().id)
    }

    /** Sky over sea, the line between them leaning by [degrees]. */
    private fun sea(degrees: Double): IntArray {
        val w = 256
        val h = 170
        return IntArray(w * h) { i ->
            val line = h / 2 + (i % w - w / 2) * tan(Math.toRadians(degrees))
            // The pixel the line crosses is part sky, part sea, as a camera draws it.
            val v = (70 + 140 * (line - i / w).coerceIn(0.0, 1.0)).toInt()
            (0xff shl 24) or (v shl 16) or (v shl 8) or v
        }
    }

    @Test
    fun readsAHorizon() {
        for (lean in listOf(0.0, 3.0, -5.0, 9.0)) assertEquals(lean, Horizon.degrees(256, 170, sea(lean))!!, 1.2)
        assertNull(Horizon.degrees(256, 170, IntArray(256 * 170) { 0x777777 }))
        // Leaves and crowds have edges every way: no horizon to judge.
        val random = java.util.Random(4)
        assertNull(Horizon.degrees(256, 170, IntArray(256 * 170) { random.nextInt(0xffffff) }))
    }

    /** One trip, every shot a view of its own; number 7 is the best looking, and blurred. */
    @Test
    fun aBlurredPhotoIsNotPickedForBeingArtistic() {
        val photos = (1L..60L).map { photo(it, start + it * HOUR / 2, lat = 30.0, lon = 35.0) }
        fun signals(quality: Float) =
            photos.associate { p ->
                p.id to
                    if (p.id == 7L) PhotoSignals(quality = quality, aesthetic = 9f, embedding = TripFixture.embedding(7), taste = 0.9f, comp = 3f, aes = 3f, tags = view + ("panning" to 0.9f))
                    else PhotoSignals(quality = 0.5f + p.id % 10 / 100f, aesthetic = 5f, embedding = TripFixture.embedding((p.id % 16).toInt()), taste = 0.1f, comp = 0f, aes = 0f, tags = view)
            }
        fun piled(quality: Float) = Culling.trip(photos, signals(quality), zone = utc).verdicts.first { it.photo.id == 7L }.pile
        assertEquals(Pile.BEST, piled(0.6f))
        assertNotEquals(Pile.BEST, piled(0.15f))
        // Out of Best, but not thrown away.
        assertTrue(piled(0.15f) != Pile.REJECTED)
    }
}
