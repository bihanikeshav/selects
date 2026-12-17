package app.selects.mobile.faces

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class FaceMatchTest {
    private val random = Random(5)

    private fun identity() = FaceClustering.unit(FloatArray(128) { random.nextGaussian().toFloat() })

    private fun old(x: Float, embedding: FloatArray?, id: Long = 1, personId: Long? = 7, px: Int = 80, score: Float = 0.9f) =
        Face(id, 100, x, 0.3f, 0.1f, 0.15f, score, px, 0.1f, null, null, personId, embedding)

    private fun now(x: Float, embedding: FloatArray?) = NewFace(x, 0.3f, 0.1f, 0.15f, 0.9f, 80, 0.1f, embedding, 1f, 1f, 0f, 0f, 0f)

    @Test
    fun aFaceInTheSamePlaceIsTheSameFace() {
        assertEquals(listOf(0 to 0), FaceMatch.same(listOf(old(0.4f, null)), listOf(now(0.41f, null))))
    }

    @Test
    fun aFaceElsewhereIsAnotherUnlessItLooksTheSame() {
        val a = identity()
        assertEquals(emptyList<Pair<Int, Int>>(), FaceMatch.same(listOf(old(0.1f, a)), listOf(now(0.7f, identity()))))
        assertEquals(listOf(0 to 0), FaceMatch.same(listOf(old(0.1f, a)), listOf(now(0.7f, a))))
    }

    @Test
    fun eachFaceIsMatchedOnceBestFirst() {
        val a = identity()
        val b = identity()
        val pairs = FaceMatch.same(listOf(old(0.1f, a, id = 1), old(0.5f, b, id = 2)), listOf(now(0.5f, b), now(0.1f, a)))
        assertEquals(setOf(0 to 1, 1 to 0), pairs.toSet())
        assertEquals(2, pairs.size)
    }

    @Test
    fun theBetterOfTwoCandidatesWins() {
        val a = identity()
        // Both new faces look the same; the one in the exact place wins, the shifted one is left over.
        assertEquals(listOf(0 to 1), FaceMatch.same(listOf(old(0.4f, a)), listOf(now(0.42f, a), now(0.4f, a))))
    }

    @Test
    fun fewClearFacesKeepTheWholeGroup() {
        val faces = listOf(old(0.1f, identity(), id = 1), old(0.2f, identity(), id = 2))
        assertEquals(faces, FaceMatch.showing(faces))
    }

    @Test
    fun facesUnlikeTheClearOnesAreLeftOut() {
        val look = identity()
        val clear = (1L..4L).map { old(0.1f, look, id = it) }
        val unlike = old(0.5f, FaceClustering.unit(FloatArray(128) { -look[it] }), id = 9, px = 20, score = 0.3f)
        val shown = FaceMatch.showing(clear + unlike + old(0.6f, null, id = 10))
        assertEquals(clear.map { it.id }, shown.map { it.id })
    }
}
