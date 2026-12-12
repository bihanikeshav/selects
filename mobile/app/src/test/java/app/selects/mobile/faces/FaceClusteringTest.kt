package app.selects.mobile.faces

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceClusteringTest {
    private val dims = 128
    private val random = Random(7)

    /** A random identity direction. */
    private fun identity(): FloatArray = FaceClustering.unit(FloatArray(dims) { random.nextGaussian().toFloat() })

    /**
     * A face of [who]: the identity plus noise, scaled so the cosine to the identity is about
     * [similarity] (real same-person faces sit around 0.6 to 0.8 to their centroid).
     */
    private fun face(who: FloatArray, similarity: Double = 0.75): FloatArray {
        val noise = FaceClustering.unit(FloatArray(dims) { random.nextGaussian().toFloat() })
        val k = Math.sqrt(1 / (similarity * similarity) - 1).toFloat()
        return FaceClustering.unit(FloatArray(dims) { who[it] + k * noise[it] })
    }

    private var nextId = 1L

    private fun faces(who: FloatArray, n: Int, good: Boolean = true) =
        List(n) { ClusterFace(nextId++, null, false, face(who), good) }

    /** Applies a result to the input, as FaceStore would, with new people given positive ids. */
    private fun applied(faces: List<ClusterFace>, result: ClusterResult, firstNewId: Long = 1000): List<ClusterFace> {
        val ids = result.newPeople.mapIndexed { i, temp -> temp to firstNewId + i }.toMap()
        val merged = result.merges.associate { (keep, drop) -> drop to keep }
        return faces.map { f ->
            val moved = f.personId?.let { merged[it] ?: it }
            val person = if (f.id in result.assignments) result.assignments[f.id]?.let { ids[it] ?: it } else moved
            f.copy(personId = person)
        }
    }

    private fun purity(faces: List<ClusterFace>, truth: Map<Long, Int>): Double {
        val byPerson = faces.filter { it.personId != null }.groupBy { it.personId }
        val right = byPerson.values.sumOf { group -> group.groupingBy { truth.getValue(it.id) }.eachCount().values.max() }
        return right.toDouble() / faces.count { it.personId != null }
    }

    @Test
    fun groupsThreePeopleApart() {
        val people = List(3) { identity() }
        val truth = HashMap<Long, Int>()
        val all = people.flatMapIndexed { i, p -> faces(p, 20 - i * 5).onEach { truth[it.id] = i } }.shuffled(random)
        val result = FaceClustering.cluster(all, emptyList())
        val after = applied(all, result)
        assertEquals(3, after.mapNotNull { it.personId }.distinct().size)
        assertEquals(1.0, purity(after, truth), 0.0)
    }

    @Test
    fun keepsIdsStableAcrossRuns() {
        val a = identity()
        val b = identity()
        val first = faces(a, 6) + faces(b, 5)
        val run1 = applied(first, FaceClustering.cluster(first, emptyList()))
        val idA = run1.first().personId!!
        val idB = run1.last().personId!!
        assertNotEquals(idA, idB)
        // More photos arrive later.
        val later = faces(a, 4) + faces(b, 4)
        val people = listOf(ClusterPerson(idA, false), ClusterPerson(idB, false))
        val run2 = applied(run1 + later, FaceClustering.cluster(run1 + later, people), firstNewId = 2000)
        assertTrue(run2.take(6).all { it.personId == idA })
        assertTrue(run2.drop(11).take(4).all { it.personId == idA })
        assertTrue(run2.drop(15).all { it.personId == idB })
        assertTrue(run2.none { (it.personId ?: 0) >= 2000 })
    }

    @Test
    fun mergesSplitPeopleButNotTwoNamedOnes() {
        val a = identity()
        val split = faces(a, 4).map { it.copy(personId = 1) } + faces(a, 4).map { it.copy(personId = 2) }
        val merged = FaceClustering.cluster(split, listOf(ClusterPerson(1, false), ClusterPerson(2, false)))
        assertEquals(listOf(1L to 2L), merged.merges)
        // The owner named both: they stay apart until the owner merges them.
        val named = FaceClustering.cluster(split, listOf(ClusterPerson(1, true), ClusterPerson(2, true)))
        assertTrue(named.merges.isEmpty())
        // A named person absorbs an unnamed one even when it is smaller.
        val one = FaceClustering.cluster(split, listOf(ClusterPerson(1, false), ClusterPerson(2, true)))
        assertEquals(listOf(2L to 1L), one.merges)
    }

    @Test
    fun weakFacesOnlyJoinEstablishedPeople() {
        val a = identity()
        val stranger = identity()
        val strong = faces(a, 5)
        val weakSame = ClusterFace(nextId++, null, false, face(a, 0.8), good = false)
        val weakStranger = ClusterFace(nextId++, null, false, face(stranger, 0.8), good = false)
        val result = FaceClustering.cluster(strong + weakSame + weakStranger, emptyList())
        val after = applied(strong + weakSame + weakStranger, result)
        assertEquals(after.first().personId, after.first { it.id == weakSame.id }.personId)
        assertNull(after.first { it.id == weakStranger.id }.personId)
        // Weak faces never start a person.
        assertEquals(1, result.newPeople.size)
    }

    @Test
    fun lockedFacesStayPut() {
        val a = identity()
        val b = identity()
        val group = faces(a, 5).map { it.copy(personId = 1) }
        // The owner put a face of b into person 1 by hand.
        val placed = ClusterFace(nextId++, 1, true, face(b), true)
        val result = FaceClustering.cluster(group + placed, listOf(ClusterPerson(1, false)))
        assertTrue(placed.id !in result.assignments)
    }

    @Test
    fun noFacesNoChanges() {
        val result = FaceClustering.cluster(emptyList(), listOf(ClusterPerson(1, false)))
        assertTrue(result.assignments.isEmpty() && result.merges.isEmpty() && result.newPeople.isEmpty())
    }
    @Test
    fun twoFacesInOnePhotoAreNeverOnePerson() {
        // Twins, or a close look-alike: very similar faces, but they appear together in photos.
        val a = identity()
        val all = (0 until 6).flatMap { photo ->
            listOf(ClusterFace(nextId++, null, false, face(a, 0.85), true, photoId = photo.toLong()), ClusterFace(nextId++, null, false, face(a, 0.85), true, photoId = photo.toLong()))
        }
        val after = applied(all, FaceClustering.cluster(all, emptyList()))
        for (photo in after.groupBy { it.photoId }.values) {
            val ids = photo.mapNotNull { it.personId }
            assertEquals(ids.size, ids.toSet().size)
        }
    }

    @Test
    fun unreadableFacesJoinNobody() {
        val a = identity()
        val strong = faces(a, 6)
        val blur = List(5) { ClusterFace(nextId++, null, false, face(a, 0.9), true, usable = false) }
        val after = applied(strong + blur, FaceClustering.cluster(strong + blur, emptyList()))
        assertTrue(after.filter { it.id in blur.map { b -> b.id } }.all { it.personId == null })
        assertTrue(after.take(6).all { it.personId != null })
    }

    @Test
    fun looseLookalikesDoNotMakeAPerson() {
        // Faces of many different people that each look a bit like a common "average face", as
        // blurry or odd detections do: no person should come out of them.
        val common = identity()
        val loose = List(12) {
            val other = identity()
            ClusterFace(nextId++, null, false, FaceClustering.unit(FloatArray(dims) { common[it] * 0.62f + other[it] * 0.78f }), true)
        }
        val result = FaceClustering.cluster(loose, emptyList())
        val after = applied(loose, result)
        val sizes = after.mapNotNull { it.personId }.groupingBy { it }.eachCount().values
        assertTrue("sizes $sizes", sizes.all { it < FaceClustering.MIN_FACES })
    }
}
