package app.selects.mobile.story

import app.selects.mobile.TripFixture.HOUR
import app.selects.mobile.TripFixture.MIN
import app.selects.mobile.TripFixture.face
import app.selects.mobile.TripFixture.faced
import app.selects.mobile.TripFixture.photo
import app.selects.mobile.TripFixture.start
import app.selects.mobile.TripFixture.utc
import app.selects.mobile.faces.Person
import org.junit.Assert.*
import org.junit.Test
import app.selects.mobile.db.Photo
import app.selects.mobile.cull.PhotoRole
import app.selects.mobile.cull.PhotoSignals
import app.selects.mobile.cull.Pile
import app.selects.mobile.cull.Verdict
import app.selects.mobile.library.PersonCard
import app.selects.mobile.library.TripCull

class ShareSetsTest {
    private val places = listOf("Leh", "Nubra", "Pangong", "Hanle")

    /** Fourteen Best photos over four places, people and views mixed, strength by id. */
    private fun best(): List<Verdict> =
        (0 until 14).map { i ->
            val role = when (i % 3) { 0 -> PhotoRole.SCENE; 1 -> PhotoRole.OWNER; else -> PhotoRole.GROUP }
            Verdict(photo(100L + i, start + i * HOUR, lat = 30.0 + i % 4, lon = 77.0), Pile.BEST, "One of the best of this trip", role = role)
        }

    private fun placeOf(p: Photo) = places[((p.latitude ?: 30.0) - 30.0).toInt()]

    @Test
    fun carouselOpensStrongAlternatesAndNeverRepeatsAPlace() {
        val strength = { p: Photo -> (p.id % 7).toDouble() + p.id / 1000.0 }
        val list = ShareSets.carousel(best(), ::placeOf, strength = strength)
        assertEquals(10, list.size)
        assertEquals(list.size, list.map { it.id }.toSet().size)
        // Opener: the strongest view or owner portrait.
        val byId = best().associateBy { it.photo.id }
        val openers = best().filter { it.role == PhotoRole.SCENE || it.role == PhotoRole.OWNER }
        assertEquals(openers.maxBy { strength(it.photo) }.photo.id, list.first().id)
        // No two from one place in a row.
        assertTrue(list.zipWithNext().none { (a, b) -> placeOf(a) == placeOf(b) })
        // Every place is in.
        assertEquals(places.toSet(), list.map(::placeOf).toSet())
        // The closer is a view or group.
        assertTrue(byId.getValue(list.last().id).role in setOf(PhotoRole.SCENE, PhotoRole.GROUP, PhotoRole.OWNER_GROUP))
    }

    @Test
    fun carouselOfAFewPhotosKeepsThemAll() {
        val few = best().take(3)
        assertEquals(3, ShareSets.carousel(few, ::placeOf, strength = { 1.0 }).size)
        assertTrue(ShareSets.carousel(emptyList(), ::placeOf, strength = { 1.0 }).isEmpty())
    }

    @Test
    fun cropCentresOnFaces() {
        val p = photo(1, start, aspect = 4.0 / 3)
        val s = faced(face(1, isMe = true, x = 0.75f, y = 0.3f, w = 0.1f, h = 0.15f))
        val frame = ShareSets.frame(p, s, 4f / 3)
        assertFalse(frame.fit)
        assertTrue("${frame.cx}", frame.cx > 0.6f)
        assertEquals(0.5f, ShareSets.frame(p, null, 4f / 3).cx, 0.001f)
    }

    private fun card(id: Long, name: String, isMe: Boolean = false, kind: String? = null) =
        PersonCard(Person(id, name, true, id.toInt(), isMe, false, null, 10, 10, kind), null, null)

    @Test
    fun friendBundlesHoldOnlyPhotosTheFriendIsIn() {
        val me = 1L
        val photos = (0 until 9).map { photo(10L + it, start + it * 10 * MIN) }
        val signals =
            mapOf(
                10L to faced(face(me, isMe = true)), // The owner alone: in no bundle.
                11L to faced(face(me, isMe = true), face(2, x = 0.6f)),
                12L to faced(face(2)),
                13L to faced(face(3)),
                14L to faced(face(2), face(3, x = 0.6f)),
                15L to faced(face(4)), // A stranger.
                16L to faced(face(2)), // Rejected.
                17L to PhotoSignals(tags = mapOf("landscape" to 0.9f)),
                18L to faced(face(890)), // Seen once, on no People page: never a row called "P890".
            )
        val verdicts = photos.map { if (it.id == 16L) Verdict(it, Pile.REJECTED, "Very blurry") else Verdict(it, Pile.KEPT, "Kept") }
        val cull = TripCull(verdicts, signals)
        val people = listOf(card(me, "You", isMe = true), card(2, "Asha"), card(3, "P3"), card(4, "P4", kind = Person.STRANGER))
        val bundles = ShareSets.friends(cull, people, me)
        assertEquals(listOf("Asha", "P3"), bundles.map { it.name })
        assertEquals(listOf(11L, 12L, 14L), bundles[0].photos.map { it.id })
        assertEquals(listOf(13L, 14L), bundles[1].photos.map { it.id })
        assertTrue(bundles.none { b -> b.photos.any { it.id == 10L || it.id == 16L || it.id == 17L } })
    }
}
