package app.selects.mobile.story

import app.selects.mobile.story.StoryAlternatives.Tier
import app.selects.mobile.TripFixture.DAY
import app.selects.mobile.TripFixture.HOUR
import app.selects.mobile.TripFixture.SEC
import app.selects.mobile.TripFixture.face
import app.selects.mobile.TripFixture.faced
import app.selects.mobile.TripFixture.photo
import app.selects.mobile.TripFixture.start
import app.selects.mobile.TripFixture.utc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.selects.mobile.db.Photo
import app.selects.mobile.cull.PhotoSignals
import app.selects.mobile.cull.Pile
import app.selects.mobile.cull.Verdict
import app.selects.mobile.TripFixture

class StoryAlternativesTest {
    private val leh = "Leh"
    private val nubra = "Nubra"

    // The frame being swapped: day 0 in Leh.
    private val frame = photo(1, start, look = 1)
    private val place = HashMap<Long, String>()

    private fun at(id: Long, taken: Long, where: String, look: Long = id) = photo(id, taken, look = look).also { place[id] = where }

    private fun trip(): List<Photo> {
        place[1] = leh
        return listOf(
            frame,
            // Other takes of the same shot, seconds later.
            at(2, start + 2 * SEC, leh, look = 1),
            at(3, start + 4 * SEC, leh, look = 1),
            // Same day in Leh, a different photo.
            at(4, start + 3 * HOUR, leh),
            // Leh, the next day.
            at(5, start + DAY, leh),
            // Same day, Nubra.
            at(6, start + 5 * HOUR, nubra),
            // Another day, another place: not an alternative.
            at(7, start + 2 * DAY, nubra),
            // Same day in Leh, but rejected.
            at(8, start + 4 * HOUR, leh).copy(decision = "reject"),
            // Another story frame (same day in Leh) and a take of it.
            at(9, start + 6 * HOUR, leh, look = 9),
            at(10, start + 6 * HOUR + 3 * SEC, leh, look = 9),
        )
    }

    private fun find(photos: List<Photo>, story: List<Photo>, signals: Map<Long, PhotoSignals> = emptyMap(), verdicts: List<Verdict>? = null) =
        StoryAlternatives.find(frame, story, photos, signals, verdicts, placeOf = { place[it.id] }, zone = utc)

    @Test
    fun tiersComeInOrderWithTheirLabels() {
        val photos = trip()
        val sections = find(photos, listOf(frame, photos.first { it.id == 9L }))
        assertEquals(listOf(Tier.MOMENT, Tier.DAY_PLACE, Tier.PLACE, Tier.DAY), sections.map { it.tier })
        assertEquals(listOf("Same moment", "Same day · Leh", "Leh, other days", "Same day"), sections.map { it.label })
        assertEquals(setOf(2L, 3L), sections[0].photos.map { it.id }.toSet())
        assertEquals(listOf(4L), sections[1].photos.map { it.id })
        assertEquals(listOf(5L), sections[2].photos.map { it.id })
        assertEquals(listOf(6L), sections[3].photos.map { it.id })
    }

    @Test
    fun storyPhotosRejectsAndTwinsOfOtherFramesAreNeverOffered() {
        val photos = trip()
        val nine = photos.first { it.id == 9L }
        val offered = find(photos, listOf(frame, nine), verdicts = listOf(Verdict(photos.first { it.id == 4L }, Pile.REJECTED, "Very blurry"))).flatMap { it.photos }.map { it.id }
        assertFalse(1L in offered) // the frame itself
        assertFalse(9L in offered) // already in the story
        assertFalse(10L in offered) // another take of a story frame
        assertFalse(8L in offered) // rejected by the owner
        assertFalse(4L in offered) // rejected by culling
        assertFalse(7L in offered) // another day, another place
    }

    @Test
    fun aViewThatRepeatsAnotherFrameMinutesLaterIsATwin() {
        val v = TripFixture.embedding(3)
        val photos = listOf(frame.also { place[1] = leh }, at(20, start + 2 * HOUR, leh), at(21, start + 2 * HOUR + 10 * 60 * SEC, leh))
        val signals = mapOf(20L to PhotoSignals(embedding = v), 21L to PhotoSignals(embedding = v))
        val offered = find(photos, listOf(frame, photos[1]), signals).flatMap { it.photos }.map { it.id }
        assertEquals(emptyList<Long>(), offered)
    }

    @Test
    fun withinATierTheSameKindOfPhotoComesFirstThenTheBetterOne() {
        place[1] = leh
        val view = at(30, start + 2 * HOUR, leh)
        val me = at(31, start + 3 * HOUR, leh)
        val meSharp = at(32, start + 4 * HOUR, leh)
        val signals =
            mapOf(
                1L to faced(face(1, isMe = true)),
                30L to PhotoSignals(quality = 0.95f, tags = mapOf("landscape" to 0.9f)),
                31L to faced(face(1, isMe = true)).copy(quality = 0.3f),
                32L to faced(face(1, isMe = true)).copy(quality = 0.7f),
            )
        val sections = find(listOf(frame, view, me, meSharp), listOf(frame), signals)
        assertEquals(listOf(32L, 31L, 30L), sections.single().photos.map { it.id })
        // Without knowing what the frame shows, the better photo leads.
        val unknown = StoryAlternatives.find(frame, listOf(frame), listOf(frame, view, me, meSharp), signals - 1L, placeOf = { place[it.id] }, zone = utc)
        assertEquals(30L, unknown.single().photos.first().id)
    }

    @Test
    fun atMostTwelveAreShown() {
        place[1] = leh
        val many = (100L until 130L).map { at(it, start + (it - 99) * 10 * 60 * SEC, leh) }
        val sections = find(listOf(frame) + many, listOf(frame))
        assertEquals(StoryAlternatives.LIMIT, sections.sumOf { it.photos.size })
    }

    @Test
    fun withoutPlaceNamesNearbyGpsIsTheSamePlace() {
        val here = photo(1, start, lat = 34.16, lon = 77.58)
        val near = photo(40, start + 2 * HOUR, lat = 34.17, lon = 77.59)
        val far = photo(41, start + 3 * HOUR, lat = 34.6, lon = 77.6)
        val sections = StoryAlternatives.find(here, listOf(here), listOf(here, near, far), zone = utc)
        assertEquals(listOf("Same day, same place", "Same day"), sections.map { it.label })
        assertEquals(listOf(40L), sections[0].photos.map { it.id })
        assertEquals(listOf(41L), sections[1].photos.map { it.id })
    }

    @Test
    fun captionsReadLikeTheStorys() {
        assertEquals("Day 2, Leh", StoryAlternatives.caption(photo(5, start + DAY), start, { leh }, utc))
        assertEquals("Day 1", StoryAlternatives.caption(photo(5, start), start, { null }, utc))
        assertTrue(StoryAlternatives.sameDay(frame, trip(), utc).all { it.taken < start + DAY })
    }
}
