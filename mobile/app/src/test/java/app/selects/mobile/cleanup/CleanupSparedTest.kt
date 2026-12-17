package app.selects.mobile.cleanup

import org.junit.Assert.assertEquals
import org.junit.Test
import app.selects.mobile.db.Photo

class CleanupSparedTest {
    private fun photo(id: Long) = Photo(id, "content://media/external/images/media/$id", "$id.jpg", "ready", null, null, null, "unreviewed", null, source = "gallery")

    private fun unit(vararg v: Float): FloatArray {
        val n = kotlin.math.sqrt(v.sumOf { (it * it).toDouble() }).toFloat()
        return FloatArray(v.size) { v[it] / n }
    }

    @Test
    fun photosLikeAKeptExampleLeaveThatPileOnly() {
        val drawing = unit(1f, 0f, 0f)
        val vectors = mapOf(1L to drawing, 2L to unit(0.95f, 0.1f, 0f), 3L to unit(0f, 1f, 0f), 9L to drawing)
        val groups = listOf(
            CleanupGroup(Cleanup.EXPOSURE, null, listOf(photo(1), photo(2), photo(3))),
            CleanupGroup(Cleanup.LOW_DETAIL, null, listOf(photo(2))),
        )
        val spared = CleanupSpared.Spared(setOf(9L), mapOf(Cleanup.EXPOSURE to setOf(9L)))
        val left = CleanupSpared.apply(groups, spared, vectors)
        assertEquals(listOf(3L), left.single { it.kind == Cleanup.EXPOSURE }.candidates.map { it.id })
        // Another pile is not touched by an example kept from this one.
        assertEquals(listOf(2L), left.single { it.kind == Cleanup.LOW_DETAIL }.candidates.map { it.id })
    }

    @Test
    fun aSparedPhotoNeverChangesWhichCopyIsKept() {
        val set = CleanupGroup(Cleanup.EXACT, photo(1), listOf(photo(2), photo(3)))
        val left = CleanupSpared.apply(listOf(set), CleanupSpared.Spared(setOf(1L, 2L), emptyMap()), emptyMap())
        assertEquals(1L, left.single().keeper!!.id)
        assertEquals(listOf(3L), left.single().candidates.map { it.id })
    }

    @Test
    fun likenessIsClosestFirst() {
        val vectors = mapOf(2L to unit(0f, 1f), 3L to unit(1f, 0.1f))
        val order = CleanupSpared.like(unit(1f, 0f), listOf(photo(2), photo(3), photo(4)), vectors)
        assertEquals(listOf(3L, 2L), order.map { it.first.id })
    }
}
