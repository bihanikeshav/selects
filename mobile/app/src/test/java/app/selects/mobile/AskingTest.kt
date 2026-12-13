package app.selects.mobile

import app.selects.mobile.faces.Face
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AskingTest {
    private fun card(id: Long, vararg likely: Pair<Long, Float>, photo: Long = id, photos: Int = 1) =
        NamelessCard(listOf(id), Face(id, photo, 0f, 0f, 0.1f, 0.1f, 0.9f, 80, 0f, null, null, null), TripFixture.photo(photo, 0), (0 until photos).mapTo(HashSet()) { photo + it * 1000 }, likely.toList())

    private val people = setOf(1L, 2L)

    @Test
    fun facesLikeOnePersonAreAskedAboutTogether() {
        val all = listOf(card(10, 1L to 0.5f, 2L to 0.4f), card(11, 1L to 0.4f), card(12, 2L to 0.6f), card(13, 1L to 0.2f))
        val step = Asking().next(all, people)!!
        assertEquals(1L, step.person)
        assertEquals(listOf(10L, 11L), step.faces.map { it.id })
        assertEquals("only the likely one starts ticked", setOf(10L), step.ticked)
        // Not them: on to the next likeliest, and what looks like nobody comes last.
        val second = Asking().confirm(step, emptySet())
        assertEquals(2L to listOf(12L, 10L), second.next(all, people)!!.let { it.person to it.faces.map { f -> f.id } })
        val third = second.confirm(second.next(all, people)!!, setOf(12L, 10L))
        assertEquals(2, third.named)
        assertEquals(null to listOf(11L, 13L), third.next(all, people)!!.let { it.person to it.faces.map { f -> f.id } })
        assertNull(third.skip(listOf(all[1])).answer(listOf(all[3])).next(all, people))
    }

    @Test
    fun twoFacesInOnePhotoAreNeverTheSamePerson() {
        val all = listOf(card(10, 1L to 0.5f, photo = 7), card(11, 1L to 0.6f, photo = 7))
        val step = Asking().next(all, people)!!
        assertEquals(listOf(11L), step.faces.map { it.id })
        // Nor on the next page, once the first is settled.
        assertNull(Asking().confirm(step, setOf(11L)).next(all, people)!!.person)
        // When the first is not them, the other may be.
        assertEquals(1L, Asking().confirm(step, emptySet()).next(all, people)!!.person)
    }

    @Test
    fun theUnknownInMostPhotosComesFirst() =
        assertEquals(listOf(11L, 10L), Asking().next(listOf(card(10), card(11, photos = 2)), people)!!.faces.map { it.id })
}
