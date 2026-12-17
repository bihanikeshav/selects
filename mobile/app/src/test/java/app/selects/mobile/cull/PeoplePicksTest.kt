package app.selects.mobile.cull

import app.selects.mobile.faces.Face
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import app.selects.mobile.db.Photo
import app.selects.mobile.story.Flipbook

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PeoplePicksTest {
    private val day = 86_400_000L

    private fun photo(id: Long, taken: Long) = Photo(id, "u$id", "$id.jpg", "ready", null, null, null, "unreviewed", null, taken = taken)

    private fun face(photo: Long, person: Long = 1, size: Float = 0.2f, closed: Float = 0f, yaw: Float = 0f, px: Int = 200) =
        Face(photo * 10 + person, photo, 0.4f, 0.3f, size, size, 0.9f, px, yaw, closed, null, person)

    private fun sig(aes: Float, vararg closed: Float, at: (Int) -> Long? = { null }) =
        PhotoSignals(aes = aes, faceList = closed.mapIndexed { i, c -> FaceSig(at(i), false, 0.1f + 0.2f * i, 0.3f, 0.12f, 0.12f, c, 120) })

    @Test
    fun theBestPhotoOfSomeoneShowsTheirFaceAndTakesOfAMomentComeLater() {
        val photos = listOf(photo(1, day), photo(2, day + 30_000), photo(3, 5 * day), photo(4, 9 * day))
        val faces = mapOf(1L to listOf(face(1)), 2L to listOf(face(2, closed = 0.9f)), 3L to listOf(face(3, size = 0.03f, yaw = 0.8f)), 4L to listOf(face(4, closed = 0.95f)))
        val best = PeoplePicks.best(photos, setOf(1L), faces, photos.associate { it.id to PhotoSignals(aes = 0.5f) })
        assertEquals(1L, best.first().id)
        assertEquals("the same moment again", 2L, best.last().id)
        assertEquals(photos.toSet(), best.toSet())
    }

    @Test
    fun forTwoPeopleBothFacesCount() {
        val photos = listOf(photo(1, day), photo(2, 3 * day))
        val faces = mapOf(1L to listOf(face(1), face(1, person = 2, size = 0.02f, closed = 0.9f)), 2L to listOf(face(2), face(2, person = 2)))
        assertEquals(2L, PeoplePicks.best(photos, setOf(1L, 2L), faces, emptyMap()).first().id)
    }

    @Test
    fun inAGroupTheTakeWithMostEyesOpenWins() {
        // The camera's own pick has two people blinking.
        val shots = listOf(photo(1, day).copy(burstBest = true), photo(2, day + 1000), photo(3, day + 2000))
        val signals = mapOf(1L to sig(0.9f, 0.9f, 0.9f, 0f, 0f), 2L to sig(0.2f, 0f, 0f, 0f, 0f), 3L to sig(0.9f, 0f, 0f, 0f, 0.9f))
        val ranked = Selection.rank(shots, Selection.model(shots, signals))
        assertEquals(2L, ranked.photos.first().id)
        assertTrue("Everyone's eyes open" in ranked.why.getValue(2L))
        assertEquals(PeoplePicks.Eyes(3, 4), PeoplePicks.eyes(signals[3L]))
    }

    @Test
    fun aFlipbookTakesOneClearFaceADayOldestFirst() {
        val photos = (0 until 200).flatMap { d -> listOf(photo(d * 2L + 1, d * day + 1), photo(d * 2L + 2, d * day + 2)) }
        val faces = photos.associate { p -> p.id to listOf(face(p.id, px = if (p.id % 2 == 0L) 200 else 90), face(p.id, person = 2)) }
        val pages = Flipbook.book(photos.shuffled(java.util.Random(1)), faces, 1, ZoneOffset.UTC).pages()
        assertEquals(Flipbook.MOST, pages.size)
        assertEquals(pages.map { it.photo.taken }.sorted(), pages.map { it.photo.taken })
        assertTrue(pages.all { it.photo.id % 2 == 0L && it.face.personId == 1L })
        assertEquals("from the first day to the last", listOf(2L, 400L), listOf(pages.first().photo.id, pages.last().photo.id))
        assertTrue("side views and blurs stay out", Flipbook.book(photos, photos.associate { it.id to listOf(face(it.id, yaw = 0.9f)) }, 1).pages().isEmpty())
    }

    @Test
    fun aFlipbookHasAsManyPhotosAsAskedFor() {
        val photos = (0 until 30).flatMap { d -> (0 until 4).map { photo(d * 4L + it + 1, d * day + 1 + it) } }
        val book = Flipbook.book(photos, photos.associate { it.id to listOf(face(it.id)) }, 1, ZoneOffset.UTC)
        assertEquals(120, book.most)
        assertEquals("one a day by itself", 30, book.usual)
        for (n in listOf(8, 29, 30, 31, 75, 120)) {
            val pages = book.pages(n)
            assertEquals(n, pages.size)
            assertEquals(n, pages.map { it.photo.id }.toSet().size)
            assertEquals(pages.map { it.photo.taken }.sorted(), pages.map { it.photo.taken })
        }
        val less = book.without(setOf(1L, 2L, 3L, 4L, 5L))
        assertEquals(115, less.most)
        assertTrue(less.pages(115).none { it.photo.id <= 5 })
        assertEquals("not more than there are", 120, book.pages(500).size)
        assertEquals(7 * 1000L + Flipbook.LAST_MS, Flipbook.lengthMs(8, 1))
        assertTrue("whole frames", Flipbook.SPEEDS.all { 30 % it == 0 } && Flipbook.SPEED in Flipbook.SPEEDS)
    }

    @Test
    fun theFaceLandsOnTheSameSpotWhateverThePhoto() {
        for ((w, h, f) in listOf(Triple(4000, 3000, face(1, size = 0.1f)), Triple(1200, 1600, face(2, size = 0.4f)))) {
            val r = Flipbook.place(f, w, h, 1080f, 1920f)
            assertEquals(540f, r.left + (f.x + f.w / 2) * r.width(), 0.5f)
            assertEquals(768f, r.top + (f.y + f.h / 2) * r.height(), 0.5f)
            assertEquals(0.26f * 1920, f.h * r.height(), 0.5f)
            assertEquals("not stretched", w.toFloat() / h, r.width() / r.height(), 0.001f)
        }
    }
}
