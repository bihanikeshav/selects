package app.selects.mobile.cull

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
import app.selects.mobile.db.Photo
import app.selects.mobile.cleanup.Cleanup
import app.selects.mobile.cleanup.CleanupGroup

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
        val stacks = Culling.stacks(burst + background(), emptyMap())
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
        assertEquals(2L, Culling.stacks(burst + background(), emptyMap()).single().pick.id)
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
        val stack = Culling.stacks(burst + background(), signals).single()
        assertEquals(2L, stack.pick.id)
        assertFalse("Camera's pick" in stack.why.getValue(1L))
    }

    @Test
    fun differentBurstsAndLookalikesOutsideTheBurstStaySeparate() {
        val a = listOf(frame(1, 0, "A", best = true, look = 5), frame(3, 600, "A", look = 5))
        val b = listOf(frame(2, 300, "B", best = true, look = 5), frame(4, 900, "B", look = 5))
        // Same look, a second later, no SEF: never joins an exact burst, but stacks with its twin.
        val retakes = listOf(frame(5, 1_500, null, look = 5), frame(6, 2_000, null, look = 5))
        val stacks = Culling.stacks(a + b + retakes + background(), emptyMap())
        assertEquals(listOf(setOf(1L, 3L), setOf(2L, 4L), setOf(5L, 6L)), stacks.map { s -> s.photos.map { it.id }.toSet() })
        assertEquals(listOf(1L, 2L), stacks.take(2).map { it.pick.id })
    }

    @Test
    fun aLoneBurstFrameIsGroupedByTheUsualRules() {
        // One frame left of a burst: it stacks with a lookalike retake like any photo.
        val photos = listOf(frame(1, 0, "Z", best = true, look = 5), frame(2, 1 * 1_000L, null, look = 5))
        val stacks = Culling.stacks(photos + background(), emptyMap())
        assertEquals(setOf(1L, 2L), stacks.single().photos.map { it.id }.toSet())
        // A burst far from anything alike stays alone.
        val alone = listOf(frame(1, 0, "Z", look = 5), frame(2, 10 * MIN, null, look = 6))
        assertTrue(Culling.stacks(alone + background(), emptyMap()).isEmpty())
    }

    /** Two frames [gapMs] apart that a model finds [cosine] alike and whose colours moved by [color] of 255. */
    private fun pair(gapMs: Long, cosine: Float, color: Int): Pair<List<Photo>, Map<Long, PhotoSignals>> {
        val grid = { v: Int -> "%02x".format(v).repeat(192) }
        val shots = listOf(frame(1, 0, null).copy(visual = grid(100), visualHash = "0"), frame(2, gapMs, null).copy(visual = grid(100 + color), visualHash = "ffffffff00000000"))
        val away = kotlin.math.sqrt(1 - cosine * cosine)
        return shots to mapOf(1L to PhotoSignals(embedding = floatArrayOf(1f, 0f)), 2L to PhotoSignals(embedding = floatArrayOf(cosine, away)))
    }

    @Test
    fun aShotRetakenWithinSecondsIsOneBurstThoughTheCameraMoved() {
        fun sets(gapMs: Long, cosine: Float, color: Int) = pair(gapMs, cosine, color).let { (shots, seen) -> Selection.groups(shots, seen).size }
        assertEquals("the same shot again", 1, sets(3_000, 0.96f, 56))
        assertEquals("another pose or view", 2, sets(3_000, 0.94f, 56))
        assertEquals("another framing altogether", 2, sets(3_000, 0.96f, 70))
        assertEquals("not seconds later", 2, sets(7_000, 0.96f, 56))
    }

    @Test
    fun cleanUpFindsTheBurstsATripDoes() {
        val (shots, seen) = pair(3_000, 0.97f, 50)
        val camera = shots.map { it.copy(source = "gallery", album = "Camera", albumId = "c", relativePath = "DCIM/Camera/") }
        assertTrue("by fingerprint alone it does not", Cleanup.suggestions(camera).none { it.kind == Cleanup.SIMILAR })
        val set = Cleanup.withBursts(Cleanup.suggestions(camera), camera, seen).single { it.kind == Cleanup.SIMILAR }
        assertEquals(setOf(1L, 2L), setOf(set.keeper!!.id) + set.candidates.map { it.id })
        // What is protected stays, and is what the set keeps.
        val guarded = Cleanup.withBursts(emptyList(), camera, seen, protected = setOf(2L)).single()
        assertEquals(2L, guarded.keeper!!.id)
        assertEquals(listOf(1L), guarded.candidates.map { it.id })
        assertTrue(Cleanup.withBursts(emptyList(), camera, seen, protected = setOf(1L, 2L)).isEmpty())
        // Pictures other people sent are no bursts of the owner's.
        val chat = camera.map { it.copy(album = "WhatsApp Images", relativePath = "WhatsApp/Media/WhatsApp Images/") }
        assertTrue(Cleanup.withBursts(emptyList(), chat, seen).isEmpty())
        // A set found both ways is still one set.
        val both = Cleanup.withBursts(listOf(CleanupGroup(Cleanup.SIMILAR, camera[0], listOf(camera[1].copy(id = 3)))), camera, seen).single()
        assertEquals(setOf(1L, 2L, 3L), setOf(both.keeper!!.id) + both.candidates.map { it.id })
    }

    @Test
    fun aRejectedTakeIsNeverTheBestAndAProtectedOneNeverGoes() {
        val (shots, seen) = pair(3_000, 0.97f, 50)
        val camera = shots.map { it.copy(source = "gallery", album = "Camera", albumId = "c", relativePath = "DCIM/Camera/") }
        val rejected = camera[0].copy(decision = "reject", score = 99)
        assertTrue("one left is no burst", Cleanup.withBursts(emptyList(), listOf(rejected, camera[1]), seen).isEmpty())
        val set = Cleanup.withBursts(listOf(CleanupGroup(Cleanup.SIMILAR, rejected, listOf(camera[1]))), emptyList(), seen).single()
        assertEquals(2L, set.keeper!!.id)
        // Found by fingerprint only, and the lower score is the one in a trip's Best.
        val favourite = CleanupGroup(Cleanup.SIMILAR, camera[0].copy(score = 10), listOf(camera[1].copy(score = 90)))
        assertEquals(1L, Cleanup.withBursts(listOf(favourite), emptyList(), seen, protected = setOf(1L)).single().keeper!!.id)
    }
}
