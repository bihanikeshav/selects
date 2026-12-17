package app.selects.mobile.story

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
import app.selects.mobile.cull.Culling
import app.selects.mobile.cull.PhotoSignals
import app.selects.mobile.cull.Pile
import app.selects.mobile.cull.Roles
import app.selects.mobile.TripFixture

class StoryPickerTest {
    private fun pick(
        photos: List<Photo>,
        count: Int,
        signals: Map<Long, PhotoSignals> = emptyMap(),
        placeOf: (Photo) -> String? = { null },
        tripStart: Long? = null,
        include: Set<Long> = emptySet(),
        exclude: Set<Long> = emptySet(),
    ) = StoryPicker.pick(photos, count, signals, null, placeOf, tripStart, utc, include, exclude)

    private fun dayNumber(p: StoryPick) = ((p.photo.taken - start) / DAY + 1).toInt()

    @Test
    fun aDarkWeakDayIsStillCovered() {
        val good1 = day(1, 0, 30, detail = { 0.05 })
        val weak = day(101, 1, 5, detail = { 0.0008 }, clipped = 0.4)
        val good3 = day(201, 2, 30, detail = { 0.05 })
        for (count in listOf(3, 5, 8)) {
            val story = pick(good1 + weak + good3, count)
            assertEquals(count, story.size)
            assertEquals(setOf(1, 2, 3), story.map(::dayNumber).toSet())
        }
    }

    @Test
    fun aDayWithOnlyPeopleShotsGivesAPeoplePick() {
        val photos = day(1, 0, 20) + day(101, 1, 20) + day(201, 2, 20)
        val signals = photos.associate { it.id to PhotoSignals(faces = if (it.id in 101..200) 2 else 0) }
        val story = pick(photos, 3, signals)
        assertEquals(Role.PEOPLE, story.single { dayNumber(it) == 2 }.role)
        assertTrue(story.filter { dayNumber(it) != 2 }.all { it.role == Role.VIEW })
    }

    @Test
    fun aWeakDayGetsBothItsViewAndItsPeople() {
        val big1 = day(1, 0, 30, detail = { 0.06 })
        val weak = day(101, 1, 8, detail = { if (it < 6) 0.003 else 0.001 })
        val big3 = day(201, 2, 30, detail = { 0.06 })
        val photos = big1 + weak + big3
        // On the weak day, only the two softest photos have people in them.
        val signals = photos.associate { it.id to PhotoSignals(faces = if (it.id >= 107L && it.id < 200) 2 else 0) }
        val story = pick(photos, 6, signals)
        val weakDay = story.filter { dayNumber(it) == 2 }
        assertEquals(setOf(Role.VIEW, Role.PEOPLE), weakDay.map { it.role }.toSet())
    }

    @Test
    fun twoPicksAreTheStartAndTheEnd() {
        val photos = (0 until 5).flatMap { d -> day(1L + d * 100, d, 12, detail = { if (d == 2) 0.09 else 0.02 }) }
        val story = pick(photos, 2)
        assertEquals(setOf(1, 5), story.map(::dayNumber).toSet())
    }

    @Test
    fun countIsClampedAndASmallTripReturnsEverythingEligible() {
        val distinct = day(1, 0, 8, gap = 30 * MIN)
        val retakes = listOf(distinct[2], distinct[5]).mapIndexed { i, p ->
            photo(50L + i, p.taken + 2 * SEC, look = p.id, detail = 0.01)
        }
        val pocket = photo(60, start + 30 * MIN + 5 * MIN, detail = 0.00001, clipped = 0.95)
        val story = pick(distinct + retakes + pocket, 20)
        assertEquals(distinct.map { it.id }.toSet(), story.map { it.photo.id }.toSet())
        assertEquals(2, pick(distinct, 1).size)
        assertEquals(20, pick(day(1, 0, 40, gap = 15 * MIN), 50).size)
    }

    @Test
    fun everyPlaceIsCoveredBeforeAnyGetsASecondPhoto() {
        val morning = day(1, 0, 40, detail = { 0.08 }, lat = 25.7, lon = 32.6, gap = 3 * MIN)
        val temple = (0 until 5).map { photo(201L + it, start + 2 * HOUR + 10 * MIN + it * 5 * MIN, detail = 0.01, lat = 25.72, lon = 32.66 + 0.2) }
        val afternoon = (0 until 40).map { photo(301L + it, start + 3 * HOUR + it * 3 * MIN, detail = 0.08, lat = 25.7, lon = 32.6) }
        val dinner = (0 until 5).map { photo(401L + it, start + 6 * HOUR + it * 5 * MIN, detail = 0.01, lat = 25.9, lon = 32.6) }
        val place = { p: Photo ->
            when {
                p.latitude == null -> null
                p.longitude!! > 32.7 -> "Karnak"
                p.latitude!! > 25.8 -> "Esna"
                else -> "Luxor"
            }
        }
        val story = pick(morning + temple + afternoon + dinner, 3, placeOf = place)
        assertEquals(setOf("Day 1, Luxor", "Day 1, Karnak", "Day 1, Esna"), story.map { it.caption }.toSet())
    }

    @Test
    fun withoutPlaceNamesGpsClustersStillSeparatePlaces() {
        val a = day(1, 0, 30, detail = { 0.08 }, lat = 25.7, lon = 32.6, gap = 4 * MIN)
        val b = (0 until 4).map { photo(101L + it, start + 2 * HOUR + 10 * MIN + it * 4 * MIN, detail = 0.01, lat = 26.0, lon = 32.6) }
        val story = pick(a + b, 2)
        assertTrue(story.any { it.photo.id > 100 })
    }

    @Test
    fun captionsCountDaysFromTheTripStartAndNamePlaces() {
        val photos = day(1, 2, 5) + day(101, 3, 5)
        val named = pick(photos, 2, placeOf = { "Luxor" }, tripStart = start)
        assertEquals(listOf("Day 3, Luxor", "Day 4, Luxor"), named.sortedBy { it.photo.taken }.map { it.caption })
        val plain = pick(photos, 2)
        assertEquals(listOf("Day 1", "Day 2"), plain.sortedBy { it.photo.taken }.map { it.caption })
    }

    @Test
    fun coverIsTheStrongestAndTheRestFollowTheTrip() {
        val photos = (0 until 4).flatMap { d -> day(1L + d * 100, d, 10) }
        val signals = photos.associate { it.id to PhotoSignals(aesthetic = if (it.id == 205L) 8.5f else 4f + (it.id % 7) / 10f, faces = 0) }
        val story = pick(photos, 6, signals)
        assertEquals(205L, story.first().photo.id)
        val rest = story.drop(1).map { it.photo.taken }
        assertEquals(rest.sorted(), rest)
    }

    @Test
    fun theOwnerIsInTheStoryWhenPossible() {
        val photos = (0 until 4).flatMap { d -> day(1L + d * 100, d, 10, detail = { 0.05 }) }
        val meId = 205L
        val signals = photos.associate {
            it.id to if (it.id == meId) PhotoSignals(faces = 1, hasMe = true, myEyesClosed = false, quality = 0.4f)
            else PhotoSignals(faces = 0, quality = 0.9f)
        }
        assertTrue(pick(photos, 4, signals).any { it.photo.id == meId })
        assertTrue(pick(photos, 4, signals).count { it.role == Role.PEOPLE } == 1)
    }

    /** Three days; each has scenes, owner portraits, and the sharpest shots are of friend 7 alone. */
    private fun friendTrip(): Pair<List<Photo>, Map<Long, PhotoSignals>> {
        val photos = (0 until 3).flatMap { d -> day(1L + d * 100, d, 24, detail = { if (it % 4 == 0) 0.09 else 0.03 }) }
        val signals =
            photos.associate {
                val i = (it.id % 100).toInt() - 1
                it.id to
                    when {
                        i % 4 == 0 -> faced(face(7), aesthetic = 8f)
                        i % 4 == 1 -> faced(face(1, isMe = true), aesthetic = 6f)
                        i % 4 == 2 -> faced(face(1, isMe = true), face(9, x = 0.1f), aesthetic = 6f)
                        else -> PhotoSignals(aesthetic = 6f, faces = 0, tags = mapOf("landscape" to 0.9f), people = emptyList(), faceList = emptyList())
                    }
            }
        return photos to signals
    }

    @Test
    fun aFriendAloneIsLeftOutUnlessAskedFor() {
        val (photos, signals) = friendTrip()
        val friend = photos.filter { (it.id % 100 - 1) % 4 == 0L }.map { it.id }.toSet()
        val story = pick(photos, 8, signals)
        assertEquals(8, story.size)
        assertTrue(story.none { it.photo.id in friend })
        val withFriend = pick(photos, 8, signals, include = setOf(7L))
        assertTrue(withFriend.any { it.photo.id in friend })
    }

    @Test
    fun excludedPeopleNeverAppear() {
        val (photos, signals) = friendTrip()
        val story = pick(photos, 10, signals, exclude = setOf(9L), include = setOf(7L))
        assertTrue(story.none { 9L in Roles.personIds(signals[it.photo.id]) })
        assertTrue(story.isNotEmpty())
    }

    @Test
    fun atLeastHalfThePeoplePhotosHaveTheOwner() {
        // Groups of friends are the strongest photos, the owner's are weaker.
        val photos = (0 until 4).flatMap { d -> day(1L + d * 100, d, 20, detail = { 0.03 }) }
        val signals =
            photos.associate {
                val i = (it.id % 100).toInt() - 1
                it.id to
                    when {
                        i % 2 == 0 -> faced(face(5), face(6, x = 0.1f), face(8, x = 0.7f), aesthetic = 9f)
                        i % 4 == 1 -> faced(face(1, isMe = true), aesthetic = 4f)
                        else -> PhotoSignals(aesthetic = 5f, faces = 0, tags = mapOf("landscape" to 0.9f), people = emptyList(), faceList = emptyList())
                    }
            }
        val story = pick(photos, 10, signals)
        val people = story.filter { signals[it.photo.id]?.faces ?: 0 > 0 }
        val owner = people.count { signals[it.photo.id]?.hasMe == true }
        assertTrue("owner $owner of ${people.size}", people.isNotEmpty() && owner * 2 >= people.size)
    }

    @Test
    fun foodAndDetailsAreAtMostATenthOfTheStory() {
        val photos = (0 until 2).flatMap { d -> day(1L + d * 100, d, 30, detail = { 0.03 }) }
        val signals =
            photos.associate {
                it.id to
                    if (it.id % 2 == 0L) PhotoSignals(aesthetic = 9f, faces = 0, tags = mapOf("food" to 0.9f))
                    else PhotoSignals(aesthetic = 5f, faces = 0, tags = mapOf("city" to 0.9f))
            }
        val story = pick(photos, 10, signals)
        assertEquals(10, story.size)
        assertTrue(story.count { it.photo.id % 2 == 0L } <= 1)
    }

    @Test
    fun noTwoPicksLookAlike() {
        val same = (0 until 3).map { photo(1L + it, start + it * MIN, look = 1, detail = 0.06) }
        val others = (0 until 3).map { photo(11L + it, start + (2 + 2 * it) * HOUR, detail = 0.03) }
        val story = pick(same + others, 3)
        assertEquals(1, story.count { it.photo.id < 10 })
    }

    @Test
    fun withoutFaceSignalsRolesAreConservative() {
        val story = pick(day(1, 0, 10) + day(101, 1, 10), 4)
        assertTrue(story.all { it.role == Role.VIEW || it.role == Role.MOMENT })
    }

    @Test
    fun rejectedPhotosNeverAppear() {
        val photos = day(1, 0, 6) + day(101, 1, 6)
        val verdicts = Culling.cull(photos, zone = utc).map { if (it.photo.id == 1L) it.copy(pile = Pile.REJECTED) else it }
        val story = StoryPicker.pick(photos, 20, verdicts = verdicts, zone = utc)
        assertEquals(11, story.size)
        assertTrue(story.none { it.photo.id == 1L })
    }

    @Test
    fun deterministicRegardlessOfInputOrder() {
        val photos = bigTrip(800)
        val signals = signalsFor(photos)
        val a = pick(photos, 12, signals, placeOf = ::cityOf)
        val b = pick(photos.shuffled(java.util.Random(3)), 12, signals, placeOf = ::cityOf)
        assertEquals(a, b)
        assertEquals(12, a.size)
        assertEquals(12, a.map { it.photo.id }.toSet().size)
    }

    @Test
    fun picksAStoryFromTwoAndAHalfThousandPhotosQuickly() {
        val photos = bigTrip(2500)
        val signals = signalsFor(photos)
        pick(photos.take(200), 10, signals, placeOf = ::cityOf) // Warm up the JIT.
        for (s in listOf(emptyMap(), signals)) {
            val began = System.nanoTime()
            val story = pick(photos, 20, s, placeOf = ::cityOf)
            val ms = (System.nanoTime() - began) / 1_000_000
            assertEquals(20, story.size)
            // GitHub's shared machines are several times slower, and vary.
            assertTrue("took $ms ms", ms < if (System.getenv("CI") != null) 3000 else 500)
            assertEquals(10, story.map(::dayNumber).toSet().size)
        }
    }

    private fun cityOf(p: Photo): String? = p.latitude?.let { "City ${((it - 25.0) / 0.3).toInt()}" }

    private fun bigTrip(size: Int): List<Photo> {
        val perDay = size / 10 + 1
        return (0 until size).map { i ->
            val d = i / perDay
            val k = i % perDay
            val retake = k % 4 == 3
            photo(
                i + 1L,
                start + d * DAY + k * 2 * MIN + if (retake) 2 * SEC - 2 * MIN else 0,
                look = if (retake) i.toLong() else i + 1L,
                detail = 0.0001 + (i * 7919 % 1000) / 10_000.0,
                lat = if (k % 7 == 0) null else 25.0 + d * 0.3,
                lon = if (k % 7 == 0) null else 32.0,
            )
        }
    }

    private fun signalsFor(photos: List<Photo>) =
        photos.associate { p ->
            p.id to PhotoSignals(
                quality = (p.id % 97) / 97f,
                aesthetic = 4f + (p.id % 13) / 4f,
                embedding = TripFixture.embedding((p.id % 16).toInt()).let { e -> FloatArray(768) { e[it % 16] / 6.9282f } },
                faces = (p.id % 4).toInt(),
                hasMe = p.id % 5 == 0L,
                eyesClosed = if (p.id % 11 == 0L) 1 else 0,
                myEyesClosed = p.id % 55 == 0L,
            )
        }
}
