package app.selects.mobile.cull

import app.selects.mobile.util.dot
import app.selects.mobile.TripFixture.HOUR
import app.selects.mobile.TripFixture.MIN
import app.selects.mobile.TripFixture.face
import app.selects.mobile.TripFixture.photo
import app.selects.mobile.TripFixture.start
import app.selects.mobile.TripFixture.utc
import app.selects.mobile.ml.LearnedTaste
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import app.selects.mobile.library.TripCull
import app.selects.mobile.TripFixture

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TasteRoundsTest {
    private val context = RuntimeEnvironment.getApplication()

    @Before fun clean() = TasteTeacher.clear(context)

    private val photos = (0 until 80).map { i -> photo(1L + i, start + (i / 20) * 24 * HOUR + (i % 20) * 20 * MIN, detail = 0.02 + (i * 37 % 50) / 1000.0, lat = 25.0 + (i / 20) * 0.5, lon = 32.0) }
    private val signals = photos.associate { p ->
        p.id to
            if (p.id % 3 == 0L) PhotoSignals(aesthetic = 5f + p.id % 5, faces = 1, hasMe = true, faceList = listOf(face(1, isMe = true)), embedding = TripFixture.embedding((p.id % 16).toInt()))
            else PhotoSignals(quality = if (p.id == 8L) 0.1f else 0.6f, aesthetic = 5f + p.id % 5, embedding = TripFixture.embedding((p.id % 16).toInt()), tags = mapOf("landscape" to 0.8f))
    }
    private val cull = Culling.trip(photos, signals, zone = utc).let { TripCull.of(it.verdicts, signals, it.stacks, it.moments) }
    private val features = { id: Long -> signals[id]?.let(LearnedTaste::features) }

    private fun round(vararg ids: Long) = TasteRound("t", ids.map { id -> photos.first { it.id == id } })

    @Test
    fun aRoundHoldsOneKindOfClearlyDifferentSharpPhotos() {
        val rounds = TasteRounds.pick("t", cull)
        assertEquals(TasteRounds.SESSION, rounds.size)
        val all = rounds.flatMap { it.photos }.map { it.id }
        assertEquals("no photo twice", all.size, all.toSet().size)
        assertFalse("a blurred photo is not worth asking about", 8L in all)
        for (r in rounds) {
            assertTrue(r.photos.size in 3..TasteRounds.SIZE)
            assertEquals(1, r.photos.map { it.id % 3 == 0L }.distinct().size)
            for (a in r.photos) for (b in r.photos) if (a.id < b.id) assertTrue(dot(signals.getValue(a.id).embedding!!, signals.getValue(b.id).embedding!!) < 0.9)
        }
        assertTrue("both portraits and views", rounds.map { it.photos[0].id % 3 == 0L }.distinct().size == 2)
        // The next session asks about other photos first.
        val seen = rounds.first().photos.map { it.id }.toSet()
        assertTrue(TasteRounds.pick("t", cull, 1, seen = seen).first().photos.none { it.id in seen })
    }

    @Test
    fun likesBecomeLabels() {
        val labels = TasteRounds.labels(listOf(TasteAnswer(round(1, 2, 4, 5), setOf(1L)), TasteAnswer(round(7, 10), setOf(7L, 10L)), TasteAnswer(round(11, 13), emptySet())))
        assertTrue(labels.none { it.tie })
        assertEquals(setOf(1L, 7L, 10L), labels.map { it.winner }.toSet())
        assertEquals(2, labels.count { it.winner == 1L })
        assertTrue(labels.filter { it.winner == 1L }.all { it.loser in setOf(2L, 4L, 5L) })
        // A screen where everything was liked is compared with what the others passed over.
        assertTrue(labels.filter { it.winner == 7L }.all { it.loser in setOf(2L, 4L, 5L, 11L, 13L) })
        assertTrue(TasteRounds.labels(listOf(TasteAnswer(round(1, 2), emptySet()))).isEmpty())
    }

    @Test
    fun onlyAddingToBestIsALike() {
        val (a, b) = photos.take(2)
        val marks = BestMarks(added = setOf(a.id))
        assertEquals(listOf(a.id to b.id), TasteRounds.decisionLabels(listOf(a, b.copy(decision = "reject")), marks).map { it.winner to it.loser })
        assertTrue(TasteRounds.decisionLabels(listOf(a, b.copy(decision = "reject")), marks, not = setOf(a.id)).isEmpty())
        assertTrue(TasteRounds.decisionLabels(listOf(a.copy(decision = "keep"), b.copy(decision = "reject")), BestMarks()).isEmpty())
    }

    @Test
    fun theListCanBePrunedUndoneAndCleared() {
        TasteTeacher.learn(context, listOf(TasteAnswer(round(1, 2, 4, 5), setOf(1L, 2L)), TasteAnswer(round(7, 10, 11), setOf(7L))), emptyList()) { features }
        assertEquals(setOf(1L, 2L, 7L), TasteTeacher.liked(context).toSet())
        assertEquals("newest first", 7L, TasteTeacher.liked(context).first())
        val before = TasteTeacher.snapshot(context)
        val old = TasteTeacher.model(context)!!

        TasteTeacher.unlike(context, setOf(1L))
        TasteTeacher.refit(context, emptyList(), features)
        assertEquals(setOf(2L, 7L), TasteTeacher.liked(context).toSet())
        assertTrue("photo 1 no longer pulls", TasteTeacher.model(context)!!.score(signals[1L])!! < old.score(signals[1L])!!)

        TasteTeacher.restore(context, before)
        assertEquals(setOf(1L, 2L, 7L), TasteTeacher.liked(context).toSet())
        assertEquals(old.score(signals[1L])!!, TasteTeacher.model(context)!!.score(signals[1L])!!, 1e-6)

        BestEdits.add(context, 40)
        assertTrue(40L in TasteTeacher.liked(context))
        TasteTeacher.clear(context)
        assertTrue(TasteTeacher.liked(context).isEmpty())
        assertNull(TasteTeacher.model(context))
        assertTrue("Best itself is not touched", 40L in BestEdits.read(context).added)
        // Liked again after clearing: it counts again.
        TasteTeacher.learn(context, listOf(TasteAnswer(round(40, 41, 43), setOf(40L))), emptyList()) { features }
        assertEquals(listOf(40L), TasteTeacher.liked(context))
        assertNotNull(TasteTeacher.model(context))
    }

    @Test
    fun takingOffTheLastPhotoForgetsTheTaste() {
        TasteTeacher.learn(context, listOf(TasteAnswer(round(1, 2, 4), setOf(1L))), emptyList()) { features }
        TasteTeacher.unlike(context, setOf(1L))
        assertNull(TasteTeacher.refit(context, emptyList(), features))
    }

    @Test
    fun aScreenWithNothingLikedIsStillAnswered() {
        TasteTeacher.learn(context, listOf(TasteAnswer(round(1, 2, 4), emptySet())), emptyList()) { features }
        assertEquals(setOf(1L, 2L, 4L), TasteTeacher.seen(context))
        assertTrue(TasteTeacher.liked(context).isEmpty())
        TasteTeacher.clear(context)
        assertTrue(TasteTeacher.seen(context).isEmpty())
    }

    @Test
    fun whatIsLeftAfterARemovalTeachesOrNothingDoes() {
        // 900 has no reading, so alone it cannot teach.
        val pairs = (0 until 12).map { LearnedTaste.Label(1, 2, 1.0) } + LearnedTaste.Label(900, 901, 1.0)
        LearnedTaste.writeAnswers(TasteTeacher.answersFile(context), pairs)
        assertTrue(TasteTeacher.refit(context, emptyList(), features) != null)
        TasteTeacher.unlike(context, setOf(1L))
        TasteTeacher.refit(context, emptyList(), features, forget = true)
        assertEquals("the old model still knew the removed photo", null, TasteTeacher.model(context))
        assertEquals(listOf(900L), TasteTeacher.liked(context))
    }

    @Test
    fun theLastLikeComesFirst() {
        fun like(id: Long, other: Long) = TasteTeacher.learn(context, listOf(TasteAnswer(round(id, other), setOf(id))), emptyList()) { features }
        like(1, 2)
        like(4, 5)
        like(1, 2)
        assertEquals(listOf(1L, 4L), TasteTeacher.liked(context))
    }

    @Test
    fun newPhotosOfAnyKindComeBeforeAnsweredOnes() {
        val views = photos.map { it.id }.filter { it % 3 != 0L }.toSet()
        val first = TasteRounds.pick("t", cull, 1, seen = views).first()
        assertTrue(first.photos.none { it.id in views })
    }

    /** The same trip again, [n] years earlier, with its own photos. */
    private fun earlier(n: Int, size: Int = photos.size): TripCull {
        val own = photos.take(size).map { it.copy(id = it.id + n * 1000L, uri = "content://t/${it.id + n * 1000L}", taken = it.taken - n * 365L * 24 * HOUR) }
        val sig = own.associate { it.id to signals.getValue(it.id - n * 1000L) }
        return Culling.trip(own, sig, zone = utc).let { TripCull.of(it.verdicts, sig, it.stacks, it.moments) }
    }

    @Test
    fun everyScreenIsFromAnotherTripAndSmallNewOnesDoNotTakeThePlaces() {
        // The six newest have too few photos to choose from: only older trips can fill the screens.
        val trips = (0 until 6).map { "small$it" to earlier(it, 2) } + (6 until 16).map { "trip$it" to earlier(it) }
        val rounds = TasteRounds.across(trips)
        assertEquals(TasteRounds.SESSION, rounds.size)
        assertEquals(TasteRounds.SESSION, rounds.map { it.tripKey }.distinct().size)
        // The next session goes to the trips that were left out.
        val seen = rounds.flatMap { r -> r.photos.map { it.id } }.toSet()
        val next = TasteRounds.across(trips, seen = seen).map { it.tripKey }
        assertTrue(next.take(2).none { key -> rounds.any { it.tripKey == key } })
        // With few trips, each comes up again rather than leaving the session short.
        assertEquals(TasteRounds.SESSION, TasteRounds.across(trips.takeLast(2)).size)
    }

    @Test
    fun theReportSaysOnlyWhatIsKnown() {
        val few = TasteOutcome(emptyList(), 5, 0.0, LearnedTaste.Proof(0, 0))
        assertTrue(app.selects.mobile.ui.tasteLine(few).startsWith("Needs about 8 more likes"))
        assertTrue("not changed" in app.selects.mobile.ui.tasteLine(few.copy(answers = 40, proof = LearnedTaste.Proof(20, 40))))
        assertTrue("8 in 10" in app.selects.mobile.ui.tasteLine(few.copy(answers = 40, weight = 0.1, proof = LearnedTaste.Proof(32, 40))))
        assertEquals(null, TasteRounds.change("t", cull, cull))
    }
}
