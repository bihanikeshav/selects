package app.selects.mobile.cull

import app.selects.mobile.TripFixture.MIN
import app.selects.mobile.TripFixture.SEC
import app.selects.mobile.TripFixture.face
import app.selects.mobile.TripFixture.faced
import app.selects.mobile.TripFixture.photo
import app.selects.mobile.TripFixture.start
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.selects.mobile.db.Photo
import app.selects.mobile.cleanup.Cleanup
import app.selects.mobile.cleanup.CleanupGroup
import app.selects.mobile.story.StoryBudget

class TakeStacksTest {
    private fun set(keeper: Photo, vararg others: Photo) = CleanupGroup(Cleanup.SIMILAR, keeper, others.toList(), others.associate { it.id to Cleanup.retakeWhy(keeper, it) })

    private fun frame(id: Long, at: Long, look: Long = 1) = photo(id, start + at, look = look)

    // ---- One moment, one stack ------------------------------------------------------------------

    @Test
    fun setsOfOneMomentSecondsApartBecomeOneStack() {
        val a = set(frame(1, 0), frame(2, 2 * SEC))
        val b = set(frame(3, 6 * SEC).copy(burstBest = true), frame(4, 8 * SEC))
        val later = set(frame(5, 10 * MIN), frame(6, 10 * MIN + 2 * SEC))
        val blur = CleanupGroup(Cleanup.LOW_DETAIL, null, listOf(frame(9, 20 * MIN, look = 9)))
        val merged = Cleanup.mergeMoments(listOf(a, blur, b, later))
        assertEquals(listOf(Cleanup.SIMILAR, Cleanup.LOW_DETAIL, Cleanup.SIMILAR), merged.map { it.kind })
        val one = merged[0]
        // The camera's pick leads; the other keeper is now just another take.
        assertEquals(3L, one.keeper!!.id)
        assertEquals(listOf(1L, 2L, 4L), one.candidates.map { it.id })
        assertEquals(setOf(1L, 2L, 4L), one.why.keys)
        assertEquals(later, merged[2])
    }

    @Test
    fun differentPeopleOrDifferentShotsStayApart() {
        val a = set(frame(1, 0), frame(2, 2 * SEC))
        val b = set(frame(3, 6 * SEC), frame(4, 8 * SEC))
        val people = mapOf(1L to faced(face(1, isMe = true)), 3L to faced(face(2)))
        assertEquals(2, Cleanup.mergeMoments(listOf(a, b)) { people[it] }.size)
        val other = set(frame(5, 6 * SEC, look = 5), frame(6, 8 * SEC, look = 5))
        assertEquals(2, Cleanup.mergeMoments(listOf(a, other)).size)
        // Two keepers the owner kept are both kept: never merged into one.
        val kept = listOf(set(frame(1, 0).copy(decision = "keep"), frame(2, 2 * SEC)), set(frame(3, 6 * SEC).copy(decision = "keep"), frame(4, 8 * SEC)))
        assertEquals(2, Cleanup.mergeMoments(kept).size)
    }

    @Test
    fun aSamsungBurstIdJoinsSetsThatLookApart() {
        val a = set(frame(1, 0, look = 1).copy(burstId = "77"), frame(2, SEC))
        val b = set(frame(3, 3 * SEC, look = 3).copy(burstId = "77"), frame(4, 4 * SEC, look = 3))
        assertEquals(1, Cleanup.mergeMoments(listOf(a, b)).size)
    }

    @Test
    fun eachMergedStackKeepsExactlyOneBest() {
        val a = set(frame(1, 0), frame(2, 2 * SEC))
        val b = set(frame(3, 6 * SEC), frame(4, 8 * SEC))
        val stacks = TakeStacks.of(Cleanup.mergeMoments(listOf(a, b)))
        assertEquals(1, stacks.size)
        assertEquals(4, stacks[0].takes.size)
        assertEquals(3, TakeStacks.clearing(stacks).size)
    }

    // ---- Extra takes, stacked behind the Best photo they repeat ------------------------------------

    @Test
    fun extraTakesStackBehindTheBestPhotoTheyRepeatWhichNeverGoes() {
        val best1 = frame(1, 0)
        val best2 = frame(10, 30 * MIN, look = 10)
        val extras = listOf(frame(2, MIN), frame(3, 2 * MIN), frame(11, 31 * MIN, look = 10))
        val pile = CleanupGroup(StoryBudget.kind("k", "Leh"), null, extras, repeats = mapOf(2L to best1, 3L to best1, 11L to best2))
        val stacks = TakeStacks.of(listOf(pile))
        assertEquals(listOf(listOf(1L, 2L, 3L), listOf(10L, 11L)), stacks.map { s -> s.takes.map { it.id } })
        assertEquals(setOf(1L), stacks[0].locked)
        // The owner prefers take 2: the Best photo still stays.
        val going = TakeStacks.clearing(stacks, chosen = mapOf(stacks[0].key to 2L)).map { it.id }
        assertEquals(listOf(3L, 11L), going)
    }

    // ---- Keep the best ------------------------------------------------------------------------------

    private val stacks =
        listOf(
            TakeStack("a", listOf(frame(1, 0), frame(2, SEC), frame(3, 2 * SEC))),
            TakeStack("b", listOf(frame(4, MIN), frame(5, MIN + SEC), frame(6, MIN + 2 * SEC).copy(decision = "keep"))),
            TakeStack("c", listOf(frame(7, 2 * MIN), frame(8, 2 * MIN + SEC)), locked = setOf(7L)),
        )

    @Test
    fun keepBestClearsExactlyTheOtherTakes() {
        assertEquals(listOf(2L, 3L, 5L, 8L), TakeStacks.clearing(stacks).map { it.id })
        // Another best chosen: the old best goes, the new one stays.
        assertEquals(listOf(1L, 3L, 5L, 8L), TakeStacks.clearing(stacks, chosen = mapOf("a" to 2L)).map { it.id })
        // A stack kept whole clears nothing.
        assertEquals(listOf(2L, 3L, 8L), TakeStacks.clearing(stacks, skip = setOf("b")).map { it.id })
    }

    @Test
    fun keepBestNeverClearsProtectedFavouriteKeptOrBestPhotos() {
        val protected = setOf(3L, 8L)
        val going = TakeStacks.clearing(stacks, chosen = mapOf("c" to 8L), protected = protected).map { it.id }
        assertEquals(listOf(2L, 5L), going)
        assertFalse(6L in going) // kept by the owner
        assertFalse(7L in going) // the trip's Best photo, though another take was chosen
        assertTrue(going.none { it in protected })
    }

    // ---- One by one -----------------------------------------------------------------------------------

    @Test
    fun walkthroughKeepBestQueuesAndKeepAllSkips() {
        var walk = StackWalk(stacks)
        assertEquals("a", walk.current!!.key)
        walk = walk.keepBest()
        assertEquals("b", walk.current!!.key)
        walk = walk.keepAll()
        assertEquals("c", walk.current!!.key)
        walk = walk.keepBest()
        assertTrue(walk.done)
        assertNull(walk.current)
        // c's best is a Best photo: its other take still goes.
        assertEquals(listOf(2L, 3L, 8L), walk.queued.map { it.id })
        assertEquals(listOf("b"), walk.keptAll.map { it.key })
    }

    @Test
    fun walkthroughChangeBestStaysOnTheStack() {
        var walk = StackWalk(stacks).changeBest(3L)
        assertEquals("a", walk.current!!.key)
        assertEquals(3L, walk.best!!.id)
        // A photo from another stack cannot be this one's best.
        assertEquals(walk, walk.changeBest(5L))
        walk = walk.keepBest()
        assertEquals(listOf(1L, 2L), walk.queued.map { it.id })
    }

    @Test
    fun backLeavesWithNothingCleared() {
        val walk = StackWalk(stacks).keepBest().keepBest().back()
        assertTrue(walk.exited)
        assertFalse(walk.done)
        assertNull(walk.current)
        assertEquals(emptyList<Photo>(), walk.queued)
    }
}
