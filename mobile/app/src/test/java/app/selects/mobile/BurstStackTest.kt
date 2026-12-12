package app.selects.mobile

import app.selects.mobile.TripFixture.HOUR
import app.selects.mobile.TripFixture.MIN
import app.selects.mobile.TripFixture.day
import app.selects.mobile.TripFixture.face
import app.selects.mobile.TripFixture.faced
import app.selects.mobile.TripFixture.photo
import app.selects.mobile.TripFixture.start
import app.selects.mobile.TripFixture.utc
import org.junit.Assert.*
import org.junit.Test

/** Samsung SEF bursts: exact stacks from the camera's burst id, with its best frame as a prior. */
class BurstStackTest {
    private val t0 = start + 5 * HOUR
    private fun background() = day(1000, 0, 20)

    private fun frame(id: Long, offsetMs: Long, burst: String?, best: Boolean = false, look: Long = id, detail: Double = 0.02) =
        photo(id, t0 + offsetMs, look = look, detail = detail).copy(burstId = burst, burstBest = best)

    @Test
    fun framesSharingABurstIdAreOneStackEvenWhenTheyLookDifferent() {
        // Different looks: the heuristic alone would leave these as four singletons.
        val burst = (0 until 4).map { frame(1L + it, it * 300L, "1439714689", best = it == 1) }
        val stacks = Culling.stacks(burst + background(), emptyMap(), utc)
        assertEquals(1, stacks.size)
        assertEquals(setOf(1L, 2L, 3L, 4L), stacks[0].photos.map { it.id }.toSet())
        assertEquals(2L, stacks[0].pick.id)
        assertTrue("Camera's pick" in stacks[0].why.getValue(2L))
    }

    @Test
    fun theCameraPickBeatsASlightlySharperFrame() {
        val burst = listOf(
            frame(1, 0, "7", detail = 0.021, look = 5),
            frame(2, 300, "7", best = true, detail = 0.02, look = 5),
            frame(3, 600, "7", detail = 0.021, look = 5),
        )
        assertEquals(2L, Culling.stacks(burst + background(), emptyMap(), utc).single().pick.id)
        val v = Culling.cull(burst + background(), zone = utc).associateBy { it.photo.id }
        for (id in listOf(1L, 3L)) {
            assertEquals("In a burst", v.getValue(id).reason)
            assertEquals(2L, v.getValue(id).betterTake)
        }
    }

    @Test
    fun theOwnersClosedEyesOverrideTheCameraPick() {
        val burst = listOf(
            frame(1, 0, "9", best = true, look = 5),
            frame(2, 300, "9", look = 5),
        )
        val signals = mapOf(
            1L to faced(face(1, isMe = true, eyesClosed = 0.95f)),
            2L to faced(face(1, isMe = true, eyesClosed = 0.05f)),
        )
        val stack = Culling.stacks(burst + background(), signals, utc).single()
        assertEquals(2L, stack.pick.id)
        assertFalse("Camera's pick" in stack.why.getValue(1L))
    }

    @Test
    fun differentBurstsAndLookalikesOutsideTheBurstStaySeparate() {
        val a = listOf(frame(1, 0, "A", best = true, look = 5), frame(3, 600, "A", look = 5))
        val b = listOf(frame(2, 300, "B", best = true, look = 5), frame(4, 900, "B", look = 5))
        // Same look, a second later, no SEF: never joins an exact burst, but stacks with its twin.
        val retakes = listOf(frame(5, 1_500, null, look = 5), frame(6, 2_000, null, look = 5))
        val stacks = Culling.stacks(a + b + retakes + background(), emptyMap(), utc)
        assertEquals(listOf(setOf(1L, 3L), setOf(2L, 4L), setOf(5L, 6L)), stacks.map { s -> s.photos.map { it.id }.toSet() })
        assertEquals(listOf(1L, 2L), stacks.take(2).map { it.pick.id })
    }

    @Test
    fun aLoneBurstFrameIsGroupedByTheUsualRules() {
        // One frame left of a burst: it stacks with a lookalike retake like any photo.
        val photos = listOf(frame(1, 0, "Z", best = true, look = 5), frame(2, 1 * 1_000L, null, look = 5))
        val stacks = Culling.stacks(photos + background(), emptyMap(), utc)
        assertEquals(setOf(1L, 2L), stacks.single().photos.map { it.id }.toSet())
        // A burst far from anything alike stays alone.
        val alone = listOf(frame(1, 0, "Z", look = 5), frame(2, 10 * MIN, null, look = 6))
        assertTrue(Culling.stacks(alone + background(), emptyMap(), utc).isEmpty())
    }
}
