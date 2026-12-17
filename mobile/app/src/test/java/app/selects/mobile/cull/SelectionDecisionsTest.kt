package app.selects.mobile.cull

import app.selects.mobile.TripFixture.DAY
import app.selects.mobile.TripFixture.HOUR
import app.selects.mobile.TripFixture.MIN
import app.selects.mobile.TripFixture.SEC
import app.selects.mobile.TripFixture.day
import app.selects.mobile.TripFixture.face
import app.selects.mobile.TripFixture.faced
import app.selects.mobile.TripFixture.photo
import app.selects.mobile.TripFixture.start
import app.selects.mobile.TripFixture.utc
import org.junit.Assert.*
import org.junit.Test
import app.selects.mobile.db.Photo
import app.selects.mobile.story.StoryPicker
import app.selects.mobile.TripFixture

/** The owner's decisions feed culling; misses are explained; technical faults rank, not remove. */
class SelectionDecisionsTest {
    private fun trip(
        photos: List<Photo>,
        signals: Map<Long, PhotoSignals> = emptyMap(),
        marks: BestMarks = BestMarks(),
        keepMotionBlur: Boolean = true,
    ) = Culling.trip(photos, signals, Strictness.BALANCED, keepMotionBlur, true, utc, marks)

    private fun TripResult.byId() = verdicts.associateBy { it.photo.id }

    private fun TripResult.best() = verdicts.filter { it.pile == Pile.BEST }.map { it.photo.id }.toSet()

    private fun List<Photo>.decide(vararg pairs: Pair<Long, String>): List<Photo> {
        val d = pairs.toMap()
        return map { p -> d[p.id]?.let { p.copy(decision = it) } ?: p }
    }

    private fun burstTrip(): List<Photo> {
        val burst = (0 until 6).map { photo(1L + it, start + 5 * HOUR + it * SEC, look = 3, detail = 0.09 - it * 0.005) }
        return burst + day(1000, 0, 64, detail = { 0.01 })
    }

    @Test
    fun aTakeChosenInABurstInheritsItsBestSlot() {
        val photos = burstTrip()
        val before = trip(photos)
        assertTrue(1L in before.best())
        assertEquals(1L, before.stacks.single().pick.id)
        // The owner keeps frame 6 (the softest) and drops the rest.
        val after = trip(photos.decide(6L to "keep", 1L to "reject", 2L to "reject", 3L to "reject", 4L to "reject", 5L to "reject"))
        val v = after.byId()
        assertEquals(Pile.BEST, v.getValue(6).pile)
        assertTrue(v.getValue(6).yours)
        assertEquals(before.best().size, after.best().size)
        val stack = after.stacks.single()
        assertEquals(6L, stack.pick.id)
        assertEquals(1L, stack.suggested.id)
        assertTrue(stack.chosenByYou)
    }

    @Test
    fun rejectingTheSuggestedTakeHandsTheSlotToTheNextTake() {
        val photos = burstTrip()
        val after = trip(photos.decide(1L to "reject"))
        val v = after.byId()
        assertEquals(Pile.REJECTED, v.getValue(1).pile)
        assertEquals(Pile.BEST, v.getValue(2).pile)
        assertEquals(trip(photos).best().size, after.best().size)
    }

    /** Two places far apart, 60 photos each, of varying sharpness. */
    private fun twoPlaces(): List<Photo> =
        (0 until 2).flatMap { place ->
            (0 until 60).map { i ->
                photo(1L + place * 100 + i, start + place * DAY + i * 10 * MIN, detail = 0.01 + (i * 37 % 60) / 1000.0, lat = 25.0 + place, lon = 32.0)
            }
        }

    @Test
    fun rejectingABestPhotoPromotesTheRunnerUpFromTheSamePlace() {
        val photos = twoPlaces()
        val before = trip(photos)
        val gone = before.verdicts.filter { it.pile == Pile.BEST && it.photo.latitude == 25.0 }.maxBy { it.photo.detail!! }.photo.id
        val after = trip(photos.decide(gone to "reject"))
        assertEquals(Pile.REJECTED, after.byId().getValue(gone).pile)
        assertEquals(before.best().size, after.best().size)
        fun at(r: TripResult) = r.verdicts.count { it.pile == Pile.BEST && it.photo.latitude == 25.0 }
        assertEquals(at(before), at(after))
        val promoted = after.best() - before.best()
        assertEquals(1, promoted.size)
        // The newcomer was flagged as a close call before.
        assertTrue(before.byId().getValue(promoted.single()).missed != null)
    }

    @Test
    fun takingAPhotoOutOfBestKeepsItAndPromotesAnother() {
        val photos = twoPlaces()
        val before = trip(photos)
        val out = before.best().first()
        val after = trip(photos, marks = BestMarks(removed = setOf(out)))
        val v = after.byId().getValue(out)
        assertEquals(Pile.KEPT, v.pile)
        assertEquals("You took this out of Best", v.missed)
        assertEquals(before.best().size, after.best().size)
    }

    @Test
    fun aPhotoTheOwnerAddsOrKeepsSkipsTheGates() {
        val photos = day(1, 0, 60, detail = { 0.02 + it / 10_000.0 }, gap = 10 * MIN)
        val signals = photos.associate { it.id to PhotoSignals(aesthetic = 5f, tags = mapOf("landscape" to 0.8f)) }.toMutableMap()
        // A receipt and a near-black, soft frame: out of Best on their own.
        signals[5L] = PhotoSignals(aesthetic = 3f, tags = mapOf("receipt" to 0.95f))
        val withDark = photos.map { if (it.id == 9L) it.copy(detail = 0.00001, clipped = 0.8) else it }
        val plain = trip(withDark, signals).byId()
        assertEquals("Document or screen", plain.getValue(5).reason)
        assertNotEquals(Pile.BEST, plain.getValue(9).pile)

        val added = trip(withDark, signals, marks = BestMarks(added = setOf(5L, 9L))).byId()
        assertEquals(Pile.BEST, added.getValue(5).pile)
        assertEquals(Pile.BEST, added.getValue(9).pile)
        assertEquals("You added this", added.getValue(5).reason)
        assertTrue(added.getValue(5).yours)
        // Added picks come on top of the budget: nothing else is pushed out.
        assertEquals(trip(withDark, signals).best().size + 2, trip(withDark, signals, marks = BestMarks(added = setOf(5L, 9L))).best().size)

        // Kept (not added): a candidate again, never a failure or a document.
        val kept = trip(withDark.decide(5L to "keep", 9L to "keep"), signals).byId()
        assertNotEquals("Document or screen", kept.getValue(5).reason)
        assertNotEquals(Pile.REJECTED, kept.getValue(9).pile)
        assertNotEquals(Pile.REVIEW, kept.getValue(9).pile)
    }

    @Test
    fun softPeoplePhotosCompeteForBestInsteadOfBeingRemoved() {
        val photos = day(1, 0, 60, gap = 10 * MIN)
        val star = photo(500, start + 3 * HOUR + 5 * MIN, detail = 0.02)
        val signals =
            (photos.associate { it.id to PhotoSignals(quality = 0.6f, aesthetic = 5f, faces = 0, tags = mapOf("landscape" to 0.8f)) } +
                (500L to faced(face(1, isMe = true), aesthetic = 9f).copy(quality = 0.18f)))
        val v = trip(photos + star, signals).byId()
        // Soft by TOPIQ (below the 0.22 line), yet a strong photo of the owner: in Best.
        assertEquals(Pile.BEST, v.getValue(500).pile)
    }

    @Test
    fun aSoftPhotoThatMissesSaysSo() {
        val photos = day(1, 0, 60, gap = 10 * MIN)
        val soft = photo(500, start + 3 * HOUR + 5 * MIN, detail = 0.0001)
        val v = trip(photos + soft).byId().getValue(500)
        assertEquals(Pile.REVIEW, v.pile)
        assertEquals("Soft focus", v.missed)
    }

    @Test
    fun keepMotionBlurForgivesPanningAndLongExposures() {
        val pan = photo(1, start + 1 * MIN, detail = 0.0001)
        val photos = listOf(pan) + day(1000, 0, 20)
        val signals = mapOf(1L to PhotoSignals(tags = mapOf("panning" to 0.8f, "city" to 0.6f)))
        assertFalse(trip(photos, signals).byId().getValue(1).reason.startsWith("Soft"))
        assertEquals("Blurred. May be motion blur.", trip(photos, signals, keepMotionBlur = false).byId().getValue(1).reason)
    }

    @Test
    fun everyCandidateThatMissesBestSaysWhy() {
        val burst = (0 until 3).map { photo(1L + it, start + 5 * HOUR + it * SEC, look = 3, detail = 0.09 - it * 0.01) }
        val photos = burst + twoPlaces().map { it.copy(id = it.id + 1000) }
        val signals = mapOf(1010L to PhotoSignals(tags = mapOf("document" to 0.95f)))
        val r = trip(photos, signals)
        val v = r.byId()
        assertEquals(Pile.BEST, v.getValue(1).pile)
        assertEquals("A sharper take of this exists", v.getValue(2).missed)
        assertEquals("Looks like a document or sign", v.getValue(1010).missed)
        assertTrue(r.verdicts.filter { it.pile == Pile.BEST }.all { it.missed == null && !it.highlight.isNullOrBlank() })
        assertTrue(r.verdicts.filter { it.pile != Pile.BEST }.all { !it.missed.isNullOrBlank() })
        val close = r.verdicts.filter { it.closeCall }
        assertTrue(close.isNotEmpty())
        assertTrue(close.none { it.pile == Pile.BEST })
        // Only the best runner-ups: one or two per place with picks.
        assertTrue(close.size <= 2 * 3)
        val known = listOf("Similar to pick #", "A sharper take", "Already ", "Just missed", "Not as strong", "Soft", "Low light", "Too dark", "Eyes are open", "Another take", "Close-ups", "Food shots", "Faces are", "Better light")
        assertTrue(close.all { c -> known.any { c.missed!!.startsWith(it) } })
    }

    @Test
    fun coverageListsEachDayAndPlaceWithItsPicks() {
        val photos = (0 until 3).flatMap { d -> day(1L + d * 100, d, 20, detail = { if (d == 2) 0.004 else 0.03 + it / 1000.0 }, lat = 25.0 + d, lon = 32.0) }
        val r = trip(photos)
        assertEquals(3, r.moments.size)
        assertEquals(listOf(0L, 1L, 2L).map { it + r.moments[0].day }, r.moments.map { it.day })
        r.moments.forEach { m ->
            assertTrue(m.best.all { it in r.best() })
            assertTrue(m.candidates.none { it in r.best() })
            assertTrue(m.candidates.size <= 4)
        }
        assertEquals(r.best().size, r.moments.sumOf { it.best.size })
    }

    @Test
    fun brokenModelScoresAreIgnoredNotFatal() {
        val photos = day(1, 0, 40, gap = 10 * MIN)
        val nan = Float.NaN
        val signals =
            photos.associate {
                it.id to
                    if (it.id % 3 == 0L) PhotoSignals(quality = nan, aesthetic = nan, aes = nan, comp = nan, taste = nan, tags = mapOf("landscape" to nan, "document" to nan))
                    else PhotoSignals(quality = 0.6f, aesthetic = 5f, taste = 0.1f * (it.id % 7), comp = 0.2f, tags = mapOf("landscape" to 0.8f))
            }
        val model = Selection.model(photos.sortedWith(Photo.BY_TIME), signals)
        assertTrue(model.g.all { it.isFinite() })
        assertTrue(model.k.all { it.isFinite() })
        val r = trip(photos.map { if (it.id == 4L) it.copy(detail = Double.NaN, clipped = Double.NaN) else it }, signals)
        assertEquals(40, r.verdicts.size)
        assertTrue(r.best().isNotEmpty())
    }

    @Test
    fun aSignInAPhotoWithPeopleIsNotADocument() {
        val s = PhotoSignals(tags = mapOf("sign" to 0.9f), faces = 1, faceList = listOf(face(1, isMe = true)))
        assertEquals(0.0, Roles.utility(s), 0.0)
        assertFalse(s.notATripPhoto)
        assertTrue(PhotoSignals(tags = mapOf("sign" to 0.9f)).notATripPhoto)
        // Below the 0.6 gate: a weak document guess stays a candidate.
        assertFalse(PhotoSignals(tags = mapOf("document" to 0.55f)).notATripPhoto)
    }

    @Test
    fun templesStatuesAndSunsetsAreScenesNotOther() {
        assertEquals("scene", Roles.kind(Roles.role(PhotoSignals(tags = mapOf("art" to 0.8f))), PhotoSignals(tags = mapOf("art" to 0.8f))))
        val sunset = PhotoSignals(tags = mapOf("silhouette" to 0.7f, "landscape" to 0.3f))
        assertEquals(PhotoRole.SCENE, Roles.role(sunset))
        // A temple: no kind tag on, but the city tag leans in more than anything object-like.
        val temple = PhotoSignals(tags = mapOf("city" to 0.35f, "detail" to 0.1f))
        assertEquals(PhotoRole.SCENE, Roles.role(temple))
        val trinket = PhotoSignals(tags = mapOf("city" to 0.3f, "detail" to 0.45f))
        assertEquals(PhotoRole.UNKNOWN, Roles.role(trinket))
    }

    @Test
    fun aMissingHashFieldNoLongerHidesHeadScores() {
        val a = PhotoSignals(aes = 1f, comp = 0.5f, taste = 0.2f)
        val b = a.copy(taste = 0.9f)
        assertNotEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a.hashCode(), a.copy(aes = 2f).hashCode())
    }

    @Test
    fun aShortStoryMayStillHaveOneFoodPhoto() {
        // Under ten picks the old cap rounded to zero: no food or detail at all, however good.
        val photos = (0 until 2).flatMap { d -> day(1L + d * 100, d, 30, detail = { 0.03 }) }
        val signals =
            photos.associate {
                it.id to
                    if (it.id % 2 == 0L) PhotoSignals(aesthetic = 9f, faces = 0, tags = mapOf("food" to 0.9f))
                    else PhotoSignals(aesthetic = 4f, faces = 0, tags = mapOf("city" to 0.9f))
            }
        val story = StoryPicker.pick(photos, 5, signals, zone = utc)
        assertEquals(5, story.size)
        assertEquals(1, story.count { it.photo.id % 2 == 0L })
    }

    @Test
    fun storyKeepsAlikeFramesWithDifferentPeople() {
        val e = TripFixture.embedding(2)
        val a = photo(1, start + 2 * HOUR, detail = 0.05)
        val b = photo(2, start + 2 * HOUR + 3 * MIN, detail = 0.05)
        val others = (0 until 4).map { photo(11L + it, start + (4 + 2 * it) * HOUR, detail = 0.03) }
        val signals =
            mapOf(
                1L to faced(face(1, isMe = true)).copy(embedding = e),
                2L to faced(face(1, isMe = true), face(2, x = 0.1f)).copy(embedding = e),
            )
        val story = StoryPicker.pick(listOf(a, b) + others, 20, signals, zone = utc)
        assertTrue(story.any { it.photo.id == 1L })
        assertTrue(story.any { it.photo.id == 2L })
    }
}
