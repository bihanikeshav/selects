package app.selects.mobile

import app.selects.mobile.faces.Face
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AskingTest {
    private fun card(id: Long, vararg likely: Pair<Long, Float>, photo: Long = id, photos: Int = 1) =
        NamelessCard(listOf(id), Face(id, photo, 0f, 0f, 0.1f, 0.1f, 0.9f, 80, 0f, null, null, null), TripFixture.photo(photo, 0), (0 until photos).mapTo(HashSet()) { photo + it * 1000 }, likely.toList())

    private val people = setOf(1L, 2L)

    private fun group(id: Long, vararg likely: Pair<Long, Float>, size: Int = 3) =
        (0 until size).map { i -> Face(id * 100 + i, id * 100 + i, 0f, 0f, 0.1f, 0.1f, 0.9f, 80, 0f, null, null, null) to TripFixture.photo(id * 100 + i, 0) }
            .let { all -> NamelessCard(all.map { it.first.id }, all[0].first, all[0].second, all.mapTo(HashSet()) { it.second.id }, likely.toList(), all = all) }

    private val everything = Asking(every = true)

    @Test
    fun onlyWhatSettlesSeveralPhotosIsAsked() {
        val all = listOf(group(10, 1L to 0.5f, size = 4), group(11, 1L to 0.37f, size = 9), group(12, 1L to 0.5f, size = 2), card(13, 1L to 0.6f), card(14))
        val step = Asking().next(all, people)!!
        assertEquals(listOf(1100L, 1000L), step.faces.map { it.id })
        assertEquals(setOf(1000L), step.ticked)
        assertEquals(2 to 0, step.left to step.minor.size)
        assertNull("then it is over", Asking().confirm(step, step.ticked).next(all, people))
    }

    @Test
    fun noIsNotFollowedByTheNextLikeliest() {
        val all = listOf(group(10, 1L to 0.5f, 2L to 0.45f))
        val no = Asking().next(all, people)!!.let { Asking().confirm(it, emptySet()) }
        assertEquals(setOf(1000L to 1L, 1001L to 1L, 1002L to 1L), no.declined)
        assertNull(no.next(all, people))
        // Going through everything, it is.
        assertEquals(2L, no.copy(every = true).next(all, people)!!.person)
    }

    @Test
    fun facesTakenOutOfAGroupAreNotThem() {
        val all = listOf(group(10, 1L to 0.5f, size = 5).copy(stack = 77), group(11, 1L to 0.5f))
        val step = Asking().next(all, people)!!
        val apart = step.apart(setOf(1000L, 1003L))
        assertEquals(setOf(1001L, 1100L), apart.ticked)
        val rest = apart.faces.first { it.id == 1001L }
        assertEquals(listOf(1001L, 1002L, 1004L), rest.ids)
        assertEquals(77L to setOf(1001L, 1002L, 1004L), rest.stack to rest.photoIds)
        assertEquals("the clearest left stands for it", 1001L, rest.face.id)
        val gone = apart.notThem(apart.ticked, setOf(1000L)).single()
        assertEquals(listOf(1000L, 1003L), gone.ids)
        assertEquals(null to 77L, gone.stack to gone.outOf)
        val next = Asking().confirm(apart, apart.ticked, setOf(1000L))
        assertEquals(setOf(1000L to 1L, 1003L to 1L), next.declined)
        assertNull(next.next(all, people))
        assertEquals("an unticked group is whole", step.copy(ticked = emptySet()), step.copy(ticked = emptySet()).apart(setOf(1000L)))
    }

    @Test
    fun facesLikeOnePersonAreAskedAboutTogether() {
        val all = listOf(card(10, 1L to 0.5f, 2L to 0.4f), card(11, 1L to 0.38f), card(12, 2L to 0.6f), card(13, 1L to 0.2f))
        val step = everything.next(all, people)!!
        assertEquals(1L, step.person)
        assertEquals(listOf(10L, 11L), step.faces.map { it.id })
        assertEquals("only the likely one starts ticked", setOf(10L), step.ticked)
        // Not them: on to the next likeliest, and what looks like nobody comes last.
        val second = everything.confirm(step, emptySet())
        assertEquals(2L to listOf(12L, 10L), second.next(all, people)!!.let { it.person to it.faces.map { f -> f.id } })
        val third = second.confirm(second.next(all, people)!!, setOf(12L, 10L))
        assertEquals(2, third.named)
        assertEquals(null to listOf(11L, 13L), third.next(all, people)!!.let { it.person to it.faces.map { f -> f.id } })
        assertNull(third.skip(listOf(all[1])).answer(listOf(all[3])).next(all, people))
    }

    @Test
    fun whatSettlesMostIsAskedFirstAndTheUntouchedAreNotRefused() {
        // Fifteen groups of several photos, and eighty single ones.
        val all = (0L until 15).map { card(100 + it, 1L to 0.5f, photo = 10_000 + it, photos = 2 + it.toInt()) } + (0L until 80).map { card(500 + it, 1L to 0.36f) }
        val step = everything.next(all, people)!!
        assertEquals("all groups, the largest first", (114L downTo 100L).toList(), step.faces.map { it.id })
        assertEquals(80, step.minor.size)
        assertEquals(15, step.left)
        // Two wrong ones unticked.
        val next = everything.confirm(step, step.ticked - 100L - 101L)
        assertEquals(setOf(100L to 1L, 101L to 1L), next.declined)
        assertEquals(13, next.named)
        // Ticked by the owner and unticked again: said about that one too.
        assertEquals(setOf(500L), everything.next(all.drop(15), people)!!.let { s -> everything.confirm(s, setOf(501L), setOf(500L)).declined }.map { it.first }.toSet())
        // Without groups, a short page of single photos: none of them ticked, one is now.
        val singles = next.next(all.drop(15), people)!!
        assertEquals(Asking.FEW to 68, singles.faces.size to singles.minor.size)
        val one = next.confirm(singles, setOf(singles.faces[0].id))
        assertEquals("the others are left for another time", next.declined, one.declined)
        assertEquals(singles.minor.map { it.id }.toSet(), one.next(all.drop(15), people)!!.let { it.faces + it.minor }.map { it.id }.toSet())
    }

    @Test
    fun twoFacesInOnePhotoAreNeverTheSamePerson() {
        val all = listOf(card(10, 1L to 0.5f, photo = 7), card(11, 1L to 0.6f, photo = 7))
        val step = everything.next(all, people)!!
        assertEquals(listOf(11L), step.faces.map { it.id })
        // Nor on the next page, once the first is settled.
        assertNull(everything.confirm(step, setOf(11L)).next(all, people)!!.person)
        // When the first is not them, the other may be.
        assertEquals(1L, everything.confirm(step, emptySet()).next(all, people)!!.person)
    }

    @Test
    fun theUnknownInMostPhotosComesFirst() =
        assertEquals(listOf(11L, 10L), everything.next(listOf(card(10), card(11, photos = 2)), people)!!.faces.map { it.id })

    private fun stack(id: Long, person: Long, vararg likely: Pair<Long, Float>) = card(id, *likely).copy(stack = person)

    @Test
    fun stacksAndFacesOfOnePersonAreAskedAboutAtOnceTheOwnerFirst() {
        val all = (0L until 10).map { stack(100 + it, 50 + it, 1L to 0.5f) } + card(10, 1L to 0.5f) + (0L until 15).map { card(200 + it, 2L to 0.5f) }
        val everyone = people + (50L until 60)
        val step = everything.next(all, everyone, first = 1)!!
        assertEquals(1L to 11, step.person to step.faces.size)
        assertEquals("without the owner, whoever has most", 2L, everything.next(all, everyone)!!.person)
        assertEquals(2L, everything.next(all, everyone, first = 1, only = 2)!!.person)
        val done = everything.confirm(step, step.ticked)
        assertNull(done.next(all, everyone, only = 1))
        // Held and given to somebody else, the others stay on the page.
        assertEquals(10, everything.answer(listOf(all[0]), named = true, person = 2).next(all, everyone, first = 1)!!.faces.size)
    }

    @Test
    fun aStackThatIsPartOfSomeoneNowIsNobodysGuess() {
        val all = listOf(stack(100, 50, 1L to 0.5f), card(10, 50L to 0.6f, 1L to 0.4f))
        val everyone = people + 50L
        val step = everything.next(all, everyone, first = 1)!!
        assertEquals(listOf(100L), step.faces.map { it.id })
        assertEquals(1L, everything.confirm(step, setOf(100L)).next(all, everyone)!!.person)
        // A stack that is not them, and like nobody else, is a person of their own: not "unknown".
        assertNull(everything.confirm(step, emptySet()).next(all.take(1), everyone))
    }
}
