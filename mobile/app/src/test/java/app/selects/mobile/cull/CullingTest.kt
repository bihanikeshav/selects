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
import app.selects.mobile.TripFixture

class CullingTest {
    private fun cull(
        photos: List<Photo>,
        signals: Map<Long, PhotoSignals> = emptyMap(),
        strictness: Strictness = Strictness.BALANCED,
        keepMotionBlur: Boolean = true,
        myEyesFirst: Boolean = true,
    ) = Culling.cull(photos, signals, strictness, keepMotionBlur, myEyesFirst, utc).associateBy { it.photo.id }

    /** Ordinary distinct photos every 20 minutes on the first day, ids from 1000. */
    private fun background(count: Int = 20) = day(1000, 0, count)

    @Test
    fun burstIsStackedBehindTheSharpestAndNothingIsRejected() {
        val details = listOf(0.01, 0.02, 0.05, 0.015, 0.012)
        val burst = details.mapIndexed { i, d -> photo(1L + i, start + 5 * HOUR + i * SEC, look = 77, detail = d) }
        val photos = burst + background()
        val v = cull(photos)
        assertNotEquals(Pile.REJECTED, v.getValue(3).pile)
        val stack = v.getValue(3).stack
        assertNotNull(stack)
        for (id in listOf(1L, 2L, 4L, 5L)) {
            assertEquals(Pile.KEPT, v.getValue(id).pile)
            assertEquals("In a burst", v.getValue(id).reason)
            assertEquals(3L, v.getValue(id).betterTake)
            assertEquals(stack, v.getValue(id).stack)
        }
        val stacks = Culling.stacks(photos, emptyMap())
        assertEquals(1, stacks.size)
        assertEquals(3L, stacks[stack!!].pick.id)
        assertEquals(listOf(3L, 2L, 4L, 5L, 1L), stacks[stack].photos.map { it.id })
        assertEquals(listOf("Sharpest"), stacks[stack].why[3L])
        assertTrue(background().none { v.getValue(it.id).stack != null })
    }

    @Test
    fun aCloseCallInABurstIsKeptInTheStackNotRejected() {
        val a = photo(1, start + 5 * HOUR, look = 9, detail = 0.05, name = "IMG_2001.jpg")
        val b = photo(2, start + 5 * HOUR + 2 * SEC, look = 9, detail = 0.049, name = "IMG_2002.jpg")
        val v = cull(listOf(a, b) + background())
        assertEquals(Pile.KEPT, v.getValue(2).pile)
        assertEquals("In a burst", v.getValue(2).reason)
        assertEquals(1L, v.getValue(2).betterTake)
        assertEquals(v.getValue(1).stack, v.getValue(2).stack)
    }

    @Test
    fun stacksNeverMixDifferentPeople() {
        val t = start + 5 * HOUR
        val frames = (0 until 6).map { photo(1L + it, t + it * 2 * SEC, look = 5, detail = 0.03) }
        val signals =
            mapOf(
                // Owner alone, then owner with friend 2, then friend 3 alone, then a stranger joins.
                1L to faced(face(1, isMe = true)),
                2L to faced(face(1, isMe = true)),
                3L to faced(face(1, isMe = true), face(2, x = 0.1f)),
                4L to faced(face(3)),
                5L to faced(face(3)),
                6L to faced(face(3), face(null, x = 0.7f)),
            )
        val v = cull(frames + background(), signals)
        assertNotNull(v.getValue(1).stack)
        assertEquals(v.getValue(1).stack, v.getValue(2).stack)
        assertNull(v.getValue(3).stack)
        assertNotNull(v.getValue(4).stack)
        assertEquals(v.getValue(4).stack, v.getValue(5).stack)
        assertNotEquals(v.getValue(1).stack, v.getValue(4).stack)
        assertNull(v.getValue(6).stack)
        val stacks = Culling.stacks(frames + background(), signals)
        assertEquals(2, stacks.size)
        for (st in stacks) assertEquals(1, st.photos.map { Roles.personIds(signals[it.id]) }.toSet().size)
    }

    @Test
    fun aFrameJoinsAStackOnlyWhenItMatchesEveryMember() {
        // A drifts into B drifts into C: A and C are not the same shot, so C starts anew.
        val t = start + 5 * HOUR
        val frames = (0 until 3).map { photo(1L + it, t + it * 3 * SEC, detail = 0.03).copy(visualHash = null, visual = null) }
        val signals =
            mapOf(
                1L to PhotoSignals(embedding = TripFixture.embedding(0, 1, 0.0f)),
                2L to PhotoSignals(embedding = TripFixture.embedding(0, 1, 0.3f)),
                3L to PhotoSignals(embedding = TripFixture.embedding(0, 1, 0.75f)),
            )
        val stacks = Culling.stacks(frames, signals)
        assertEquals(1, stacks.size)
        assertEquals(setOf(1L, 2L), stacks[0].photos.map { it.id }.toSet())
    }

    @Test
    fun differentScenesMinutesApartAreNotABurst() {
        val a = photo(1, start + 5 * HOUR, look = 1)
        val b = photo(2, start + 5 * HOUR + 3 * SEC, look = 2)
        val c = photo(3, start + 5 * HOUR + 1 * MIN, look = 1) // Same look, but a minute later.
        val v = cull(listOf(a, b, c) + background())
        assertTrue(listOf(1L, 2L, 3L).none { v.getValue(it).pile == Pile.REJECTED })
    }

    @Test
    fun embeddingsDetectNearDuplicatesWithoutFingerprints() {
        val a = photo(1, start + 5 * HOUR, detail = 0.05).copy(visualHash = null, visual = null)
        val b = photo(2, start + 5 * HOUR + 3 * SEC, detail = 0.02).copy(visualHash = null, visual = null)
        val c = photo(3, start + 5 * HOUR + 6 * SEC, detail = 0.02).copy(visualHash = null, visual = null)
        val signals =
            mapOf(
                1L to PhotoSignals(embedding = TripFixture.embedding(0)),
                2L to PhotoSignals(embedding = TripFixture.embedding(0, mix = 0.12f)),
                3L to PhotoSignals(embedding = TripFixture.embedding(5)),
            )
        val v = cull(listOf(a, b, c) + background(), signals)
        assertEquals(Pile.KEPT, v.getValue(2).pile)
        assertEquals("In a burst", v.getValue(2).reason)
        assertEquals(1L, v.getValue(2).betterTake)
        assertNotEquals(Pile.REJECTED, v.getValue(3).pile)
        assertNull(v.getValue(3).stack)
    }

    @Test
    fun pocketShotIsRejectedEvenWhenAlone() {
        val pocket = photo(1, start + 14 * HOUR, detail = 0.00001, clipped = 0.95)
        val v = cull(listOf(pocket) + background())
        assertEquals(Pile.REJECTED, v.getValue(1).pile)
        assertEquals("Taken by accident", v.getValue(1).reason)
    }

    @Test
    fun softPhotoGoesToTheOwnerNotTrash() {
        val blurry = photo(1, start + 1 * MIN, detail = 0.0001)
        val v = cull(listOf(blurry) + background())
        assertEquals(Pile.REVIEW, v.getValue(1).pile)
        assertEquals("Blurred. May be motion blur.", v.getValue(1).reason)
    }

    @Test
    fun veryBlurryPhotoIsRejected() {
        val blurry = photo(1, start + 1 * MIN, detail = 0.00001)
        val v = cull(listOf(blurry) + background())
        assertEquals(Pile.REJECTED, v.getValue(1).pile)
        assertEquals("Very blurry", v.getValue(1).reason)
    }

    @Test
    fun theOnlyPhotoOfAMomentGoesToReviewNotTrash() {
        // Two soft photos in a room an hour after anything else: keep the better one in view.
        val a = photo(1, start + 14 * HOUR, detail = 0.0001)
        val b = photo(2, start + 14 * HOUR + 2 * MIN, detail = 0.00012)
        val dark = photo(3, start + 2 * DAY, detail = 0.01, clipped = 0.8)
        val v = cull(listOf(a, b, dark) + background())
        assertEquals(Pile.REVIEW, v.getValue(1).pile)
        assertEquals(Pile.REVIEW, v.getValue(2).pile)
        assertEquals("Blurred. Only photo of this moment.", v.getValue(2).reason)
        assertEquals(Pile.REVIEW, v.getValue(3).pile)
        assertEquals("Too dark or bright. Only photo of this moment.", v.getValue(3).reason)
    }

    @Test
    fun darkPhotoNextToGoodOnesIsRejected() {
        val dark = photo(1, start + 1 * MIN, detail = 0.01, clipped = 0.8)
        val v = cull(listOf(dark) + background())
        assertEquals(Pile.REVIEW, v.getValue(1).pile)
        assertEquals("Very dark or bright", v.getValue(1).reason)
    }

    @Test
    fun strictnessShiftsTechnicalThresholds() {
        val soft = photo(1, start + 1 * MIN, detail = 0.0002, clipped = 0.7)
        val photos = listOf(soft) + background()
        assertTrue(cull(photos, strictness = Strictness.RUTHLESS).getValue(1).reason in setOf("Very dark or bright", "Blurred. May be motion blur."))
        assertFalse(cull(photos, strictness = Strictness.BALANCED).getValue(1).reason in setOf("Very dark or bright", "Blurred. May be motion blur."))
        assertFalse(cull(photos, strictness = Strictness.GENTLE).getValue(1).reason in setOf("Very dark or bright", "Blurred. May be motion blur."))
    }

    @Test
    fun motionBlurWithSharpSubjectIsKeptWhenAllowed() {
        val pan = photo(1, start + 1 * MIN, detail = 0.0001)
        val signals = mapOf(1L to PhotoSignals(subjectSharp = true))
        val photos = listOf(pan) + background()
        assertNotEquals(Pile.REJECTED, cull(photos, signals).getValue(1).pile)
        assertEquals(Pile.REVIEW, cull(photos, signals, keepMotionBlur = false).getValue(1).pile)
    }

    @Test
    fun mlQualityReplacesTheDetailHeuristic() {
        val photos = listOf(photo(1, start + 1 * MIN, detail = 0.05)) + background()
        val v = cull(photos, mapOf(1L to PhotoSignals(quality = 0.18f, faces = 2)))
        assertEquals(Pile.REVIEW, v.getValue(1).pile)
        assertEquals("Faces are blurred", v.getValue(1).reason)
        val bad = cull(photos, mapOf(1L to PhotoSignals(quality = 0.05f, faces = 2)))
        assertEquals(Pile.REJECTED, bad.getValue(1).pile)
    }

    @Test
    fun screenshotsInsideATripAreRejected() {
        val shot = photo(1, start + 1 * MIN, name = "Screenshot_20250310.png", aspect = 0.45)
        val v = cull(listOf(shot) + background())
        assertEquals(Pile.REJECTED, v.getValue(1).pile)
        assertEquals("Screenshot or graphic, not a trip photo", v.getValue(1).reason)
    }

    @Test
    fun closedEyesLoseToABurstSiblingWithEyesOpen() {
        val open = photo(1, start + 5 * HOUR, look = 4, detail = 0.02, name = "IMG_1986.jpg")
        val closed = photo(2, start + 5 * HOUR + 2 * SEC, look = 4, detail = 0.05, name = "IMG_1988.jpg")
        val signals =
            mapOf(
                1L to PhotoSignals(faces = 1, hasMe = true, eyesClosed = 0, myEyesClosed = false),
                2L to PhotoSignals(faces = 1, hasMe = true, eyesClosed = 1, myEyesClosed = true),
            )
        val v = cull(listOf(open, closed) + background(), signals)
        assertNotEquals(Pile.REJECTED, v.getValue(1).pile)
        assertEquals(Pile.KEPT, v.getValue(2).pile)
        assertEquals("In a burst", v.getValue(2).reason)
        assertEquals(1L, v.getValue(2).betterTake)
        val stack = Culling.stacks(listOf(open, closed) + background(), signals).single()
        assertEquals(1L, stack.pick.id)
        assertEquals(listOf("Eyes open"), stack.why[1L])
        assertEquals(listOf("Sharpest"), stack.why[2L])
    }

    @Test
    fun closedEyesAloneNeverDemoteAPhoto() {
        // Eyes closed can be the shot: with no sharper take of the same moment, nothing changes.
        val photos = day(1, 0, 35)
        val star = photo(100, start + 30 * MIN + 5 * MIN, detail = 0.08)
        val signals = mapOf(100L to PhotoSignals(faces = 3, hasMe = true, eyesClosed = 2, myEyesClosed = true))
        assertEquals(Pile.BEST, cull(photos + star, signals).getValue(100).pile)
    }

    @Test
    fun bestIsAboutOneInTwelveAndFollowsStrictness() {
        val photos = (0 until 5).flatMap { d -> day(1L + d * 100, d, 70, detail = { i -> 0.005 + (i * 37 % 100) / 1000.0 }, gap = 10 * MIN) }
        fun best(s: Strictness) = cull(photos, strictness = s).values.count { it.pile == Pile.BEST }
        assertTrue(best(Strictness.BALANCED) in 27..33)
        assertTrue(best(Strictness.GENTLE) > best(Strictness.BALANCED))
        assertTrue(best(Strictness.RUTHLESS) < best(Strictness.BALANCED))
    }

    @Test
    fun bestIsSpreadAcrossTheTrip() {
        val great = day(1, 0, 300, detail = { 0.05 + it / 100_000.0 }, gap = 2 * MIN)
        val fine = day(1001, 1, 50, detail = { 0.02 })
        val v = cull(great + fine)
        val best = v.values.filter { it.pile == Pile.BEST }
        assertTrue(best.size in 25..35)
        assertTrue(best.any { it.photo.id > 1000 })
    }

    @Test
    fun neverTwoBestFromTheSameBurst() {
        val burst = (0 until 6).map { photo(1L + it, start + 5 * HOUR + it * SEC, look = 3, detail = 0.09 - it * 0.0001) }
        val v = cull(burst + day(1000, 0, 64, detail = { 0.01 }))
        assertEquals(1, burst.count { v.getValue(it.id).pile == Pile.BEST })
    }

    @Test
    fun documentsAndScreensAreNeverBest() {
        val photos = day(1, 0, 60, detail = { if (it % 5 == 0) 0.09 else 0.02 }, gap = 10 * MIN)
        // The sharpest, best-rated photos are receipts and screens.
        val signals =
            photos.associate {
                it.id to
                    if (it.id % 5 == 1L) PhotoSignals(aesthetic = 8f, tags = mapOf("document" to 0.9f, "screen" to 0.2f))
                    else PhotoSignals(aesthetic = 5f, tags = mapOf("landscape" to 0.8f))
            }
        val v = cull(photos, signals)
        val utility = photos.filter { it.id % 5 == 1L }
        assertTrue(utility.none { v.getValue(it.id).pile == Pile.BEST })
        assertTrue(utility.all { v.getValue(it.id).pile == Pile.KEPT && v.getValue(it.id).reason == "Document or screen" })
        assertTrue(utility.all { v.getValue(it.id).role == PhotoRole.UTILITY })
        assertEquals(5, v.values.count { it.pile == Pile.BEST })
    }

    @Test
    fun bestCoversEveryPlaceWithFifteenPhotos() {
        // Five places, far apart, from a long stay to a short stop with dull light.
        val sizes = listOf(150, 80, 40, 20, 15)
        var id = 1L
        val photos =
            sizes.flatMapIndexed { place, size ->
                (0 until size).map { i ->
                    val dull = place == 4
                    photo(id++, start + place * DAY + i * 5 * MIN, detail = if (dull) 0.006 else 0.02 + (i * 37 % 50) / 1000.0, lat = 25.0 + place * 0.5, lon = 32.0)
                }
            }
        val v = cull(photos)
        val best = v.values.filter { it.pile == Pile.BEST }
        assertEquals(25, best.size)
        for (place in sizes.indices) assertTrue("place $place", best.any { it.photo.latitude == 25.0 + place * 0.5 })
        // The long stay gets the most, but not everything.
        val perPlace = best.groupingBy { it.photo.latitude }.eachCount()
        assertTrue(perPlace.getValue(25.0) < 15)
    }

    @Test
    fun fillingBestNeverPilesIntoOnePlace() {
        // A long, sharp stay at one place and two short, dull stops: filling the budget would
        // take almost everything from the stay. The place cap holds; the rest are close calls.
        var id = 1L
        val stay = (0 until 240).map { i -> photo(id++, start + i * 3 * MIN, detail = 0.08 + i / 100_000.0, lat = 25.0 + (i / 20) * 0.002, lon = 32.0) }
        val stopA = (0 until 20).map { i -> photo(id++, start + DAY + i * 20 * MIN, detail = 0.004, lat = 26.0, lon = 32.0) }
        val stopB = (0 until 20).map { i -> photo(id++, start + 2 * DAY + i * 20 * MIN, detail = 0.004, lat = 27.0, lon = 32.0) }
        val v = cull(stay + stopA + stopB)
        val best = v.values.filter { it.pile == Pile.BEST }
        val fromStay = best.count { it.photo.id <= 240 }
        assertTrue("stay $fromStay of ${best.size}", fromStay <= maxOf(3, kotlin.math.ceil(0.35 * 23).toInt()))
        assertTrue(v.values.any { it.missed == "Already $fromStay picks from this place" })
        assertTrue(v.values.count { it.closeCall && it.photo.id <= 240 } >= 3)
    }

    @Test
    fun oneStopNeverGivesMoreThanThreePicksOrTwoWithinSeconds() {
        var id = 1L
        // Forty sharp frames at one viewpoint, 15 seconds apart, then ordinary photos elsewhere.
        val viewpoint = (0 until 40).map { i -> photo(id++, start + i * 15 * SEC, detail = 0.09, lat = 25.0, lon = 32.0) }
        val rest = (0 until 200).map { i -> photo(id++, start + 2 * HOUR + i * 10 * MIN, detail = 0.02, lat = 25.0 + i * 0.01, lon = 32.0) }
        val v = cull(viewpoint + rest)
        val picks = viewpoint.filter { v.getValue(it.id).pile == Pile.BEST }
        assertTrue("${picks.size}", picks.size in 1..3)
        assertTrue(picks.zipWithNext().all { (a, b) -> b.taken - a.taken >= 20 * SEC })
    }

    @Test
    fun aTripAtOnePlaceStillGetsItsFullBest() {
        val photos = (0 until 240).map { i -> photo(1L + i, start + (i / 40) * DAY + (i % 40) * 15 * MIN, detail = 0.02 + (i * 37 % 50) / 1000.0, lat = 25.0, lon = 32.0) }
        val best = cull(photos).values.count { it.pile == Pile.BEST }
        assertTrue("$best", best >= 15)
    }

    @Test
    fun ownerPortraitsAreSpreadAcrossPlaces() {
        // Four places, each with ten portraits of the owner and twenty views. The first place's
        // portraits are the best of the trip.
        var id = 1L
        val signals = HashMap<Long, PhotoSignals>()
        val photos =
            (0 until 4).flatMap { place ->
                (0 until 30).map { i ->
                    val p = photo(id++, start + place * DAY + i * 10 * MIN, detail = 0.03, lat = 25.0 + place * 0.5, lon = 32.0)
                    signals[p.id] =
                        if (i % 3 == 0) faced(face(1, isMe = true), aesthetic = if (place == 0) 9f else 6f)
                        else PhotoSignals(aesthetic = 5f + (i % 7) / 10f, faces = 0, tags = mapOf("landscape" to 0.8f))
                    p
                }
            }
        val v = cull(photos, signals)
        val best = v.values.filter { it.pile == Pile.BEST }
        val owner = best.filter { it.role == PhotoRole.OWNER }
        val perPlace = owner.groupingBy { it.photo.latitude }.eachCount()
        assertTrue("owner portraits by place $perPlace", perPlace.values.all { it <= 2 })
        assertEquals(4, perPlace.size)
        // Views are not crowded out.
        assertTrue(best.any { it.role == PhotoRole.SCENE })
    }

    @Test
    fun rolesComeFromFacesAndTags() {
        val photos = day(1, 0, 8)
        val signals =
            mapOf(
                1L to faced(face(1, isMe = true)),
                2L to faced(face(1, isMe = true), face(2, x = 0.1f)),
                3L to faced(face(2), face(3, x = 0.1f), face(4, x = 0.7f)),
                4L to faced(face(2)),
                5L to PhotoSignals(faces = 0, tags = mapOf("landscape" to 0.9f), faceList = emptyList(), people = emptyList()),
                6L to PhotoSignals(tags = mapOf("food" to 0.9f)),
                7L to PhotoSignals(tags = mapOf("detail" to 0.9f)),
                8L to PhotoSignals(tags = mapOf("screen" to 0.95f)),
            )
        val v = cull(photos, signals)
        assertEquals(
            listOf(PhotoRole.OWNER, PhotoRole.OWNER_GROUP, PhotoRole.GROUP, PhotoRole.FRIEND, PhotoRole.SCENE, PhotoRole.FOOD, PhotoRole.DETAIL, PhotoRole.UTILITY),
            (1L..8L).map { v.getValue(it).role },
        )
        // Tags alone, no face pass: a selfie is the owner's; a person of unknown identity is UNKNOWN.
        assertEquals(PhotoRole.OWNER, Roles.role(PhotoSignals(faces = 1, tags = mapOf("selfie" to 0.8f, "people" to 0.9f))))
        assertEquals(PhotoRole.UNKNOWN, Roles.role(PhotoSignals(faces = 1, tags = mapOf("people" to 0.9f))))
        assertEquals(PhotoRole.UNKNOWN, Roles.role(null))
    }

    @Test
    fun aDarkNightShotWithAStrongFrameIsNotPenalisedForExposure() {
        val photos = day(1, 0, 60, gap = 10 * MIN)
        val night = photo(500, start + 13 * HOUR + 5 * MIN, detail = 0.02, clipped = 0.55)
        val signals =
            (photos + night).associate {
                it.id to PhotoSignals(aesthetic = if (it.id == 500L) 9f else 5f, faces = 0, tags = if (it.id == 500L) mapOf("night" to 0.9f, "city" to 0.9f) else mapOf("landscape" to 0.8f))
            }
        assertEquals(Pile.BEST, cull(photos + night, signals).getValue(500).pile)
    }

    @Test
    fun aestheticRankLiftsAStrongCompositionOverASharperPhoto() {
        val photos = day(1, 0, 70, detail = { if (it == 10) 0.01 else 0.03 }, gap = 10 * MIN)
        val signals = photos.associate { it.id to PhotoSignals(aesthetic = if (it.id == 11L) 9f else 5f) }
        val v = cull(photos, signals)
        assertEquals(Pile.BEST, v.getValue(11).pile)
    }

    @Test
    fun nearTheCutoffGoesToReview() {
        val photos = day(1, 0, 70, detail = { 0.03 - it * 0.00001 }, gap = 10 * MIN)
        val v = cull(photos).values
        assertEquals(6, v.count { it.pile == Pile.BEST })
        assertTrue(v.any { it.pile == Pile.REVIEW && it.reason == "Nearly one of the best" })
    }

    @Test
    fun everyPhotoGetsOneVerdictInInputOrder() {
        val photos = day(1, 0, 30).shuffled(java.util.Random(4))
        val verdicts = Culling.cull(photos, zone = utc)
        assertEquals(photos.map { it.id }, verdicts.map { it.photo.id })
        assertTrue(verdicts.none { it.reason.contains('—') || it.reason.isBlank() })
        assertTrue(Culling.cull(emptyList()).isEmpty())
    }

    @Test
    fun deterministicRegardlessOfInputOrder() {
        val photos = syntheticTrip(600)
        val a = cull(photos).mapValues { listOf(it.value.pile, it.value.reason, it.value.betterTake, it.value.stack, it.value.role) }
        val b = cull(photos.shuffled(java.util.Random(9))).mapValues { listOf(it.value.pile, it.value.reason, it.value.betterTake, it.value.stack, it.value.role) }
        assertEquals(a, b)
    }

    @Test
    fun cullsATwoAndAHalfThousandPhotoTripQuickly() {
        val photos = syntheticTrip(2500)
        val signals =
            photos.associate { p ->
                p.id to PhotoSignals(
                    quality = (p.id % 97) / 97f,
                    aesthetic = 4f + (p.id % 13) / 4f,
                    embedding = TripFixture.embedding((p.id / 3 % 16).toInt()).let { e -> FloatArray(768) { e[it % 16] / 6.9282f } },
                    faces = (p.id % 4).toInt(),
                    hasMe = p.id % 5 == 0L,
                    eyesClosed = if (p.id % 11 == 0L) 1 else 0,
                    myEyesClosed = p.id % 55 == 0L,
                    tags = mapOf("people" to (p.id % 4) / 4f, "landscape" to (p.id % 3) / 3f, "document" to if (p.id % 40 == 0L) 0.9f else 0.1f),
                    people = (0 until (p.id % 4).toInt()).map { it + 1L },
                    faceList = (0 until (p.id % 4).toInt()).map { face(it + 1L, isMe = it == 0 && p.id % 5 == 0L, x = 0.1f + it * 0.25f) },
                )
            }
        Culling.cull(photos.take(200), signals, zone = utc) // Warm up the JIT.
        for (s in listOf(emptyMap(), signals)) {
            val began = System.nanoTime()
            val verdicts = Culling.cull(photos, s, zone = utc)
            val ms = (System.nanoTime() - began) / 1_000_000
            assertEquals(2500, verdicts.size)
            // GitHub's shared machines are several times slower, and vary.
            assertTrue("took $ms ms", ms < if (System.getenv("CI") != null) 3000 else 500)
            assertTrue(verdicts.count { it.pile == Pile.BEST } in 150..230)
        }
    }

    /** Ten days; every fourth photo is a two-second retake of the one before. */
    private fun syntheticTrip(size: Int): List<Photo> {
        val perDay = size / 10 + 1
        return (0 until size).map { i ->
            val d = i / perDay
            val k = i % perDay
            val retake = k % 4 == 3
            val taken = start + d * DAY + k * 2 * MIN + if (retake) 2 * SEC - 2 * MIN else 0
            photo(
                i + 1L,
                taken,
                look = if (retake) i.toLong() else i + 1L,
                detail = 0.0001 + (i * 7919 % 1000) / 10_000.0,
                clipped = if (i % 50 == 0) 0.8 else 0.05,
                lat = 25.0 + d * 0.3,
                lon = 32.0,
            )
        }
    }
}
