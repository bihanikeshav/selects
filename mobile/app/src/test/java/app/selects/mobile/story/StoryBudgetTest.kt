package app.selects.mobile.story

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import app.selects.mobile.db.Photo

class StoryBudgetTest {
    private fun photo(id: Long, minute: Long) =
        Photo(id, "content://media/external/images/media/$id", "$id.jpg", "ready", null, null, null, "unreviewed", null, taken = minute * 60_000, source = "gallery")

    private fun unit(vararg v: Float): FloatArray {
        val n = kotlin.math.sqrt(v.sumOf { (it * it).toDouble() }).toFloat()
        return FloatArray(v.size) { v[it] / n }
    }

    @Test
    fun extraTakesOfTheSamePeopleGoButOtherMomentsStay() {
        val view = unit(1f, 0.05f, 0f)
        val photos = (1L..9L).map { photo(it, it) } + photo(20, 200)
        val emb = photos.associate { it.id to view } + (9L to unit(0f, 1f, 0f))
        val people = mapOf(1L to setOf(7L), 2L to setOf(7L), 3L to setOf(7L), 4L to setOf(7L), 5L to setOf(7L), 6L to setOf(7L), 7L to setOf(7L), 8L to setOf(8L), 9L to setOf(7L), 20L to setOf(7L))
        val trip = StoryBudget.Trip("k", "Nepal", photos, story = setOf(1L), keep = emptySet())
        val pile = StoryBudget.piles(listOf(trip), { emb[it] }, { people[it] }).single()
        // 2-7: same person, same view, minutes apart. 8: someone else. 9: another view. 20: hours later.
        assertEquals((2L..7L).toList(), pile.candidates.map { it.id })
        assertEquals("Nepal", StoryBudget.title(pile.kind))
        assertTrue(StoryBudget.isStory(pile.kind))
    }

    @Test
    fun aFewRepeatsAreNotWorthAPile() {
        val photos = (1L..3L).map { photo(it, it) }
        val e = unit(1f, 0f)
        assertTrue(StoryBudget.piles(listOf(StoryBudget.Trip("k", "T", photos, setOf(1L), emptySet())), { e }, { emptySet() }).isEmpty())
    }
}
