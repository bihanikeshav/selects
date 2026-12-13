package app.selects.mobile.faces

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.selects.mobile.ml.Float16
import java.util.Random
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FaceStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var store: FaceStore
    private val random = Random(3)

    @Before
    fun setup() {
        context.deleteDatabase(FaceStore.DB_NAME)
        store = FaceStore(context)
    }

    @After
    fun cleanup() = store.close()

    private fun identity() = FaceClustering.unit(FloatArray(128) { random.nextGaussian().toFloat() })

    private fun like(who: FloatArray): FloatArray {
        val noise = FaceClustering.unit(FloatArray(128) { random.nextGaussian().toFloat() })
        return FaceClustering.unit(FloatArray(128) { who[it] + 0.8f * noise[it] })
    }

    private fun newFace(embedding: FloatArray?, px: Int = 80, closed: Float = 0.1f, sunglasses: Float = 0f, x: Float = 0.4f, score: Float = 0.9f, yaw: Float = 0.1f) =
        NewFace(x, 0.3f, 0.1f, 0.15f, score, px, yaw, embedding, 1f - closed, 1f - closed, sunglasses, 0f, 0f)

    /** Saves photos with faces of the given identities and clusters them. */
    private fun library(vararg photos: List<FloatArray>): List<Long> {
        val ids = photos.indices.map { 100L + it }
        store.save(photos.mapIndexed { i, who -> PhotoFaces(ids[i], 1, who.mapIndexed { k, e -> newFace(like(e), x = 0.1f + 0.3f * k) }) })
        FaceWorker.cluster(store, refine = true)
        return ids
    }

    @Test
    fun savesAndLoadsFaces() {
        val e = identity()
        val ids = store.save(listOf(PhotoFaces(1, 42, listOf(newFace(e, closed = 0.9f), newFace(null, px = 18))), PhotoFaces(2, 7, emptyList())))
        assertEquals(2, ids.getValue(1).size)
        assertEquals(mapOf(1L to 42L, 2L to 7L), store.done())
        val faces = store.faces(listOf(1, 2), withEmbedding = true)
        assertEquals(setOf(1L), faces.keys)
        val first = faces.getValue(1).first { it.embedding != null }
        assertEquals(0.9f, first.eyesClosed!!, 1e-6f)
        assertEquals(0.4f, first.x, 1e-6f)
        // Float16 storage keeps unit embeddings within half precision.
        for (i in e.indices) assertEquals(e[i], first.embedding!![i], 1e-3f)
        // Saving a photo again replaces its faces.
        store.save(listOf(PhotoFaces(1, 43, listOf(newFace(e)))))
        assertEquals(1, store.faces(listOf(1)).getValue(1).size)
        assertEquals(43L, store.done().getValue(1))
        store.forget(listOf(1))
        assertTrue(store.faces(listOf(1)).isEmpty())
        assertFalse(1L in store.done())
    }

    /** "Fix dates for Instagram" changes only the date of a file; the owner had to name the faces in it again. */
    @Test
    fun aChangedFileKeepsWhoIsInIt() {
        val me = identity()
        val other = identity()
        val (face) = store.save(listOf(PhotoFaces(1, 10, listOf(newFace(me, x = .1f), newFace(other, x = .6f))))).getValue(1)
        val palak = store.placeNew(listOf(face), "Palak")
        store.setCover(palak, 1)
        val second = store.faces(listOf(1)).getValue(1).first { it.id != face }.id
        store.refuse(listOf(second), palak)
        val again = store.save(listOf(PhotoFaces(1, 20, listOf(newFace(like(other), x = .6f), newFace(like(me), x = .1f))))).getValue(1)
        val now = store.faces(listOf(1)).getValue(1).associateBy { it.id }
        assertEquals(palak to true, now.getValue(again[1]).let { it.personId to it.locked })
        assertNull(now.getValue(again[0]).personId)
        assertEquals(setOf(again[0] to palak), store.refused())
        FaceWorker.cluster(store, refine = true)
        assertEquals(palak, store.face(again[1])!!.personId)
        assertEquals("the chosen picture too", again[1], store.person(palak)!!.coverFaceId)
        // The file cannot be read for once: nothing is lost.
        store.save(listOf(PhotoFaces(1, 30, emptyList(), failed = true)))
        assertEquals(palak, store.face(again[1])!!.personId)
        assertEquals(30L, store.done().getValue(1))
    }

    @Test
    fun aCopyGetsTheAnswersOfThePhotoItReplaces() {
        val me = identity()
        fun copy(e: FloatArray) = FaceClustering.unit(FloatArray(128) { e[it] + 0.02f * random.nextGaussian().toFloat() })
        val (face) = store.save(listOf(PhotoFaces(1, 10, listOf(newFace(me))))).getValue(1)
        val palak = store.placeNew(listOf(face), "Palak")
        store.setCover(palak, 1)
        store.forget(listOf(1))
        // Another person does not inherit the name, the copy does.
        val new = store.save(listOf(PhotoFaces(2, 10, listOf(newFace(identity()))), PhotoFaces(3, 10, listOf(newFace(copy(me))))))
        assertNull(store.face(new.getValue(2).single())!!.personId)
        assertEquals(palak, store.face(new.getValue(3).single())!!.personId)
        FaceWorker.cluster(store, refine = true)
        assertEquals(new.getValue(3).single(), store.person(palak)!!.coverFaceId)
    }

    /** The owner is in most photos, so most tiny faces are theirs too: that must not make their clear faces unreadable. */
    @Test
    fun whoeverIsInMostPhotosIsStillFound() {
        val me = identity()
        val tiny = (1L..40L).map { PhotoFaces(it, 1, listOf(newFace(FaceClustering.unit(FloatArray(128) { i -> me[i] + 0.12f * random.nextGaussian().toFloat() }), px = 25))) }
        val clear = (41L..60L).map { PhotoFaces(it, 1, listOf(newFace(like(me), px = 90))) }
        store.save(tiny + clear)
        FaceWorker.cluster(store, refine = true)
        assertTrue(store.people().single().faces >= 20)
    }

    @Test
    fun answersThatDisagreeAreNotCopied() {
        val me = identity()
        val (a) = store.save(listOf(PhotoFaces(1, 10, listOf(newFace(me))))).getValue(1)
        val palak = store.placeNew(listOf(a), "Palak")
        val (b) = store.save(listOf(PhotoFaces(2, 10, listOf(newFace(me))))).getValue(2)
        store.unplace(listOf(b))
        store.refuse(listOf(b), palak)
        val (c) = store.save(listOf(PhotoFaces(3, 10, listOf(newFace(me))))).getValue(3)
        assertNull(store.face(c)!!.personId)
        assertFalse(store.face(c)!!.locked)
    }

    @Test
    fun undoingAJoinGivesBackTheAnswersOfPhotosThatAreGone() {
        val me = identity()
        val other = identity()
        val palak = store.placeNew(store.save(listOf(PhotoFaces(1, 10, listOf(newFace(me))), PhotoFaces(2, 10, listOf(newFace(like(me)))))).values.flatten(), "Palak")
        val friend = store.placeNew(store.save(listOf(PhotoFaces(3, 10, listOf(newFace(other))), PhotoFaces(4, 10, listOf(newFace(like(other)))))).values.flatten(), "Friend")
        store.forget(listOf(3))
        store.unjoin(store.join(listOf(friend), palak))
        val (again) = store.save(listOf(PhotoFaces(9, 10, listOf(newFace(other))))).getValue(9)
        assertEquals(friend, store.face(again)!!.personId)
    }

    @Test
    fun readingAgainKeepsThePeople() {
        val me = identity()
        val ids = library(listOf(me), listOf(me), listOf(me), listOf(me))
        val person = store.people().single().id
        store.readAgain(ids.take(1))
        assertEquals(-1L, store.done().getValue(ids[0]))
        assertEquals(person, store.faces(ids.take(1)).getValue(ids[0]).single().personId)
    }

    @Test
    fun sunglassesHideTheEyes() {
        store.save(listOf(PhotoFaces(1, 1, listOf(newFace(identity(), closed = 0.9f, sunglasses = 0.95f)))))
        assertNull(store.faces(listOf(1)).getValue(1).single().eyesClosed)
    }

    @Test
    fun findsPeopleNumbersThemAndAnswersQueries() {
        val me = identity()
        val friend = identity()
        val stranger = identity()
        val photos = library(
            listOf(me), listOf(me, friend), listOf(me), listOf(friend, me), listOf(me), listOf(friend), listOf(stranger),
        )
        val people = store.people()
        assertEquals(listOf("P1", "P2"), people.map { it.name })
        assertEquals(listOf(5, 3), people.map { it.faces })
        val p1 = people[0]
        val p2 = people[1]
        // The stranger has one face: a person, but not shown and without a number.
        assertEquals(3, store.people(all = true).size)
        assertEquals(photos.filterIndexed { i, _ -> i in setOf(0, 1, 2, 3, 4) }, store.photosOf(p1.id))
        val inPhotos = store.peopleIn(photos)
        assertEquals(setOf(p1.id, p2.id), inPhotos.getValue(photos[1]).map { it.id }.toSet())
        assertFalse(inPhotos.getValue(photos[6]).single().known)
        // P1 is suggested as "me" until the owner says otherwise.
        assertEquals(p1.id to false, store.me()!!.let { it.first.id to it.second })
        store.setMe(p2.id)
        assertEquals(p2.id to true, store.me()!!.let { it.first.id to it.second })
        store.rename(p2.id, "  Asha ")
        assertEquals("Asha", store.person(p2.id)!!.name)
        store.rename(p2.id, " ")
        assertEquals("P2", store.person(p2.id)!!.name)

        val info = Faces.faceSignals(store, photos)
        assertEquals(true, info.getValue(photos[1]).hasMe)
        assertEquals(false, info.getValue(photos[0]).hasMe)
        assertEquals(2, info.getValue(photos[1]).faces)
        assertEquals(false, info.getValue(photos[1]).myEyesClosed)
        assertEquals(0, info.getValue(photos[1]).eyesClosed)
    }

    @Test
    fun numbersStayWhenCountsChange() {
        val a = identity()
        val b = identity()
        library(listOf(a), listOf(a), listOf(a), listOf(a), listOf(b), listOf(b), listOf(b))
        val before = store.people().associate { it.id to it.name }
        // b becomes more frequent later; numbers do not change.
        store.save((0 until 5).map { PhotoFaces(500L + it, 1, listOf(newFace(like(b)))) })
        FaceWorker.cluster(store, refine = true)
        val after = store.people().associate { it.id to it.name }
        assertEquals(before, after)
    }

    @Test
    fun mergeHideAndMove() {
        val a = identity()
        val b = identity()
        library(listOf(a), listOf(a), listOf(a), listOf(b), listOf(b), listOf(b))
        val (p1, p2) = store.people()
        store.rename(p2.id, "Ravi")
        store.merge(p1.id, p2.id)
        val merged = store.person(p1.id)!!
        assertEquals("Ravi", merged.name)
        assertEquals(6, merged.faces)
        assertNull(store.person(p2.id))
        // Clustering does not split what the owner merged.
        FaceWorker.cluster(store, refine = true)
        assertEquals(6, store.person(p1.id)!!.faces)

        store.hide(p1.id)
        assertTrue(store.people().none { it.id == p1.id })
        assertTrue(store.people(all = true).first { it.id == p1.id }.hidden)

        val face = store.facesOf(p1.id).first()
        store.moveFace(face.id, null)
        FaceWorker.cluster(store, refine = true)
        assertNull(store.face(face.id)!!.personId)
        assertNotNull(store.person(p1.id)!!.coverFaceId)
    }

    @Test
    fun float16PackingRoundTrips() {
        val e = identity()
        val packed = Float16.pack(e)
        assertEquals(256, packed.size)
        val back = Float16.unpack(packed)
        var dot = 0f
        for (i in e.indices) dot += e[i] * back[i]
        assertEquals(1f, dot, 1e-3f)
        assertArrayEquals(back, Float16.unpack(Float16.pack(back)), 0f)
    }
    @Test
    fun suggestsSplitPeopleAndRemembersAnswers() {
        val a = identity()
        val b = identity()
        library(listOf(a), listOf(a), listOf(a), listOf(b), listOf(b), listOf(b))
        val ids = store.people().map { it.id }
        assertEquals(2, ids.size)
        // Pretend one person was split: give both the same average face.
        store.saveCentroids(mapOf(ids[0] to a, ids[1] to FaceClustering.unit(FloatArray(128) { a[it] + 0.3f * b[it] })))
        val hints = store.mergeSuggestions()
        assertEquals(1, hints.size)
        store.notSame(ids[1], ids[0])
        assertTrue(store.mergeSuggestions().isEmpty())
        // Hidden people stay reachable.
        store.hide(ids[0])
        assertEquals(listOf(ids[0]), store.hiddenPeople().map { it.id })
        store.hide(ids[0], false)
        assertTrue(store.hiddenPeople().isEmpty())
    }
    @Test
    fun findsPhotosWithOnlyOnePerson() {
        val me = identity()
        val friend = identity()
        val photos = library(listOf(friend), listOf(friend), listOf(friend, me), listOf(friend), listOf(me), listOf(me), listOf(me), listOf(me))
        val friendId = store.people().first { it.faces == 4 }.id
        assertEquals(listOf(photos[0], photos[1], photos[3]), store.onlyPhotosOf(friendId))
        // A clear stranger next to them: not "only them" any more. A far-off passer-by is fine.
        store.save(listOf(PhotoFaces(photos[0], 2, listOf(newFace(like(friend)), newFace(identity(), px = 90, x = 0.6f)))))
        store.save(listOf(PhotoFaces(photos[1], 2, listOf(newFace(like(friend)), newFace(identity(), px = 26, x = 0.6f)))))
        FaceWorker.cluster(store, refine = true)
        assertEquals(listOf(photos[1], photos[3]), store.onlyPhotosOf(friendId))
    }
    @Test
    fun statuesAndStrangersLeavePeople() {
        val a = identity()
        val statue = identity()
        val photos = library(listOf(a), listOf(a), listOf(a), listOf(a, statue), listOf(statue), listOf(statue))
        val statueId = store.people().first { it.faces == 3 }.id
        store.setKind(statueId, Person.ART)
        assertEquals(1, store.people().size)
        assertEquals(Person.ART, store.hiddenPeople().single().kind)
        // A statue's face does not make a photo a photo of people.
        val info = Faces.faceSignals(store, photos)
        assertEquals(1, info.getValue(photos[3]).faces)
        assertEquals(0, info.getValue(photos[4]).faces)
        // Regrouping keeps the mark.
        FaceWorker.cluster(store, refine = true)
        assertEquals(Person.ART, store.person(statueId)!!.kind)
        store.showAgain(statueId)
        assertEquals(2, store.people().size)
    }
    @Test
    fun afterAMergeOffersLookalikes() {
        val a = identity()
        val b = identity()
        val c = identity()
        library(listOf(a), listOf(a), listOf(a), listOf(b), listOf(b), listOf(b), listOf(c), listOf(c), listOf(c), listOf(a, c))
        val people = store.people()
        val ida = people.first { it.faces == 4 && store.centroids().getValue(it.id).let { v -> FaceClustering.dot(v, a) > 0.8f } }.id
        val idb = people.first { it.faces == 3 }.id
        val idc = people.first { it.id != ida && it.id != idb }.id
        // b looks like a (one person split in two); c does too, but shares a photo with a.
        store.saveCentroids(mapOf(idb to FaceClustering.unit(FloatArray(128) { a[it] + 0.5f * b[it] }), idc to FaceClustering.unit(FloatArray(128) { a[it] + 0.5f * c[it] })))
        assertEquals(listOf(idb), store.similarTo(ida).map { it.first })
        store.notSame(ida, idb)
        assertTrue(store.similarTo(ida).isEmpty())
    }

    @Test
    fun findsPhotosOfOnlyStrangers() {
        val friend = identity()
        val stranger = identity()
        val photos = library(listOf(friend), listOf(friend), listOf(friend, stranger), listOf(stranger), listOf(stranger))
        val strangerId = store.people().first { FaceClustering.dot(store.centroids().getValue(it.id), stranger) > 0.8f }.id
        assertTrue(store.strangerPhotos().isEmpty())
        store.setKind(strangerId, Person.STRANGER)
        // Only the photos with just the stranger; the one with the friend stays.
        assertEquals(listOf(photos[3], photos[4]), store.strangerPhotos().sorted())
    }

    /** A face exactly [cosine] alike to [who]. */
    private fun partly(who: FloatArray, cosine: Float): FloatArray {
        val other = identity()
        val along = FaceClustering.dot(other, who)
        val away = FaceClustering.unit(FloatArray(128) { other[it] - along * who[it] })
        return FloatArray(128) { cosine * who[it] + kotlin.math.sqrt(1 - cosine * cosine) * away[it] }
    }

    @Test
    fun aFaceThatMatchedNobodyIsOfferedWithWhoItMayBe() {
        val palak = identity()
        val friend = identity()
        // Palak from the side, and a little like a friend too: too unsure to join her without asking.
        val away = partly(palak, 0f)
        val side = FaceClustering.unit(FloatArray(128) { 0.53f * palak[it] + 0.38f * friend[it] + 0.76f * away[it] })
        store.save((0 until 8).map { PhotoFaces(100L + it, 1, listOf(newFace(like(palak)), newFace(like(friend), x = 0.7f))) } + PhotoFaces(200, 1, listOf(newFace(side))))
        FaceWorker.cluster(store, refine = true)
        val palakId = store.peopleIn(listOf(100L)).getValue(100L).map { it.id }.maxBy { id -> FaceClustering.dot(store.centroids().getValue(id), palak) }
        val stray = store.strays(listOf(200L)).single()
        assertTrue("not on the People page", stray.person.id !in store.people().map { it.id })
        assertEquals(listOf(200L), stray.photos)
        assertEquals(palakId, stray.likely.first().first)
        assertTrue("nothing in other photos", store.strays(listOf(100L)).isEmpty())
        assertTrue("offered to merge", store.mergeSuggestions().any { it.first == palakId && it.second == stray.person.id })
        store.notSame(palakId, stray.person.id)
        assertTrue(store.strays(listOf(200L)).single().likely.none { it.first == palakId })
        store.merge(palakId, stray.person.id)
        assertTrue(200L in store.photosOf(palakId))
        assertTrue(store.strays(listOf(200L)).isEmpty())
    }

    @Test
    fun aFaceFromTheSideJoinsWhenNobodyElseComesNear() {
        val palak = identity()
        val friend = identity()
        store.save((0 until 8).map { PhotoFaces(100L + it, 1, listOf(newFace(like(palak)), newFace(like(friend), x = 0.7f))) } + PhotoFaces(200, 1, listOf(newFace(partly(palak, 0.6f)))) + PhotoFaces(201, 1, listOf(newFace(partly(palak, 0.3f)))))
        FaceWorker.cluster(store, refine = true)
        val palakId = store.people().maxBy { FaceClustering.dot(store.centroids().getValue(it.id), palak) }.id
        assertTrue(200L in store.photosOf(palakId))
        assertFalse(201L in store.photosOf(palakId))
    }

    @Test
    fun theSameDayTellsWhoAFaceFromTheSideIs() {
        val palak = identity()
        val friend = identity()
        // From the side: hardly like her face from the front, but like her other side views of that day.
        val side = partly(palak, 0.42f)
        val hour = 3_600_000L
        val photos = (0 until 8).map { PhotoFaces(100L + it, 1, listOf(newFace(like(palak)), newFace(like(friend), x = 0.7f))) }
        store.save(photos + PhotoFaces(200, 1, listOf(newFace(side))) + PhotoFaces(201, 1, listOf(newFace(like(side)))) + PhotoFaces(202, 1, listOf(newFace(like(side)))) + PhotoFaces(203, 1, listOf(newFace(like(side)))))
        store.taken = { (photos.map { it.photoId } + listOf(200L, 201L, 202L)).associateWith { it * 1000 } + (203L to 1000 * hour) }
        FaceWorker.cluster(store, refine = true)
        val id = store.people().maxBy { FaceClustering.dot(store.centroids().getValue(it.id), palak) }.id
        store.place(listOf(200L, 201L).map { store.faces(listOf(it)).getValue(it).single().id }, id)
        FaceWorker.cluster(store, refine = true)
        assertTrue("the same day", 202L in store.photosOf(id))
        val other = store.faces(listOf(202L)).getValue(202L).single()
        assertFalse("not the owner's word", other.locked)
        // The owner says no: it stays no.
        store.unplace(listOf(other.id))
        store.refuse(listOf(other.id), id)
        FaceWorker.cluster(store, refine = true)
        assertFalse(202L in store.photosOf(id))
    }

    @Test
    fun onlyAsksAboutFacesThatAreWorthIt() {
        val me = identity()
        val known = (0 until 8).map { PhotoFaces(100L + it, 1, listOf(newFace(like(me)))) }
        val passer = identity()
        val shoe = partly(me, 0.4f)
        store.save(known + PhotoFaces(200, 1, listOf(newFace(passer))) + PhotoFaces(201, 1, listOf(newFace(shoe).copy(score = 0.65f))) + PhotoFaces(202, 1, listOf(newFace(partly(me, 0.4f)))))
        FaceWorker.cluster(store, refine = true)
        assertEquals("like someone known", listOf(202L), store.nameless().flatMap { n -> n.faces.map { it.photoId } })
        assertEquals(setOf(200L, 201L, 202L), store.nameless(worthAsking = false).flatMap { n -> n.faces.map { it.photoId } }.toSet())
    }

    @Test
    fun facesAlikeAreOneQuestion() {
        val me = identity()
        val known = (0 until 8).map { PhotoFaces(100L + it, 1, listOf(newFace(like(me)))) }
        val once = partly(me, 0.43f)
        val same = (0 until 3).map { PhotoFaces(300L + it, 1, listOf(newFace(FaceClustering.unit(FloatArray(128) { i -> once[i] + 0.015f * random.nextGaussian().toFloat() })))) }
        store.save(known)
        FaceWorker.cluster(store, refine = true)
        store.save(same + PhotoFaces(400, 1, listOf(newFace(partly(me, 0.43f)))))
        assertEquals(setOf(setOf(300L, 301L, 302L), setOf(400L)), store.nameless().map { n -> n.faces.map { it.photoId }.toSet() }.toSet())
    }

    @Test
    fun aFaceThatIsNotThemIsNotAskedAboutWithOneThatMayBe() {
        val me = identity()
        val once = partly(me, 0.43f)
        fun again() = newFace(FaceClustering.unit(FloatArray(128) { i -> once[i] + 0.015f * random.nextGaussian().toFloat() }))
        store.save((0 until 8).map { PhotoFaces(100L + it, 1, listOf(newFace(like(me)))) })
        FaceWorker.cluster(store, refine = true)
        val ids = store.save(listOf(PhotoFaces(300, 1, listOf(again())), PhotoFaces(301, 1, listOf(again()))))
        val id = store.people().first().id
        store.refuse(ids.getValue(301), id)
        val asked = store.nameless().single { it.likely.firstOrNull()?.first == id }
        assertEquals(listOf(300L), asked.faces.map { it.photoId })
    }

    @Test
    fun facesOfOneGuessThatLookAlikeAreOneQuestion() {
        val me = identity()
        val side = partly(me, 0.55f)
        // About 0.5 alike: too little on its own, enough when both look like the same person.
        fun turned() = FaceClustering.unit(FloatArray(128) { i -> side[i] + 0.08f * random.nextGaussian().toFloat() })
        store.taken = { emptyMap() }
        store.save((0 until 8).map { PhotoFaces(100L + it, 1, listOf(newFace(like(me)))) })
        FaceWorker.cluster(store, refine = true)
        val id = store.people().first().id
        store.save((300L..305L).map { PhotoFaces(it, 1, listOf(newFace(turned()))) })
        val asked = store.nameless().filter { it.likely.firstOrNull()?.first == id }
        assertTrue("fewer questions than faces: ${asked.map { it.faces.size }}", asked.size < asked.sumOf { it.faces.size })
        assertTrue(asked.all { n -> n.faces.map { it.photoId }.toSet().size == n.faces.size })
    }

    /** Eight photos of somebody, and [n] from a side that is near enough to ask. */
    private fun someoneWithDoubts(n: Int, at: Long = 300): Pair<Long, FloatArray> {
        val me = identity()
        val side = partly(me, 0.52f)
        store.taken = { emptyMap() }
        store.save((0 until 8).map { PhotoFaces(100L + it, 1, listOf(newFace(like(me)))) })
        FaceWorker.cluster(store, refine = true)
        store.save((0 until n).map { PhotoFaces(at + it, 1, listOf(newFace(like(side)))) })
        return store.people().first().id to side
    }

    private val phone: Context = ApplicationProvider.getApplicationContext()

    private fun photos(list: List<Nameless>) = list.flatMap { n -> n.faces.map { it.photoId } }.toSet()

    @Test
    fun savedQuestionsOpenAtOnceWithoutWhatWasSettled() {
        val (id, _) = someoneWithDoubts(5)
        assertEquals(null, Questions.saved(phone))
        val found = Questions.fresh(phone)
        assertEquals((300L..304L).toSet(), photos(found))
        fun open() = Questions.saved(phone)!!.let { it.current to photos(it.list) }
        assertEquals("nothing changed", true to photos(found), open())
        store.place(listOf(found.first().faces.first().id), id)
        assertEquals("without the one named by now", false to photos(found) - found.first().faces.first().photoId, open())
        Questions.fresh(phone)
        assertTrue("looked at again", open().first)
        // Not them: that is the end of it, whoever else they resemble.
        store.refuse(Questions.saved(phone)!!.list.flatMap { n -> n.faces.map { it.id } }, id)
        assertEquals(emptySet<Long>(), open().second)
    }

    @Test
    fun answersLeadToNoNewQuestionsButNewPhotosDo() {
        val (id, side) = someoneWithDoubts(2)
        assertEquals("two photos are not worth a question", emptySet<Long>(), photos(Questions.fresh(phone)))
        // The same two again after something else changed, and a third that was there before.
        store.notSame(id, 9_999)
        assertEquals(emptySet<Long>(), photos(Questions.fresh(phone)))
        store.save((400L..402L).map { PhotoFaces(it, 1, listOf(newFace(like(side)))) })
        val now = Questions.fresh(phone)
        assertTrue("three new photos are", photos(now).containsAll((400L..402L).toList()))
        store.refuse(now.flatMap { n -> n.faces.map { it.id } }, id)
        assertEquals("asked once", emptySet<Long>(), photos(Questions.fresh(phone)))
        store.notSame(id, 9_998)
        assertEquals(emptySet<Long>(), photos(Questions.fresh(phone)))
    }

    @Test
    fun whatIsNoFaceIsNotAskedAbout() {
        val weights = NotFace.get(phone)
        val lamp = FloatArray(512) { i -> -NotFaceWeights.at(phone, i) }.let(FaceClustering::unit)
        fun face(look: FloatArray, score: Float) = Face(1, 1, .4f, .3f, .1f, .15f, score, 80, 0f, null, null, null, look)
        val face = face(lamp, 0.6f)
        assertTrue(weights.of(face) < NotFace.LEAST)
        assertTrue(weights.doubtful(face, 0.36f))
        assertFalse("it looks like somebody", weights.doubtful(face, 0.5f))
        assertFalse(weights.doubtful(face(FaceClustering.unit(FloatArray(512) { i -> NotFaceWeights.at(phone, i) }), 0.9f), 0f))
    }

    private object NotFaceWeights {
        fun at(context: Context, i: Int) = java.nio.ByteBuffer.wrap(context.assets.open("not-face.bin").use { it.readBytes() }).order(java.nio.ByteOrder.LITTLE_ENDIAN).getFloat(i * 4)
    }

    @Test
    fun theFacesToReadAgainAreCounted() {
        store.save(listOf(PhotoFaces(1, 7, listOf(newFace(identity()))), PhotoFaces(2, 7, emptyList())))
        assertEquals(0, store.waitingAgain())
        store.readAgain(listOf(1))
        assertEquals(1, store.waitingAgain())
    }

    @Test
    fun anotherPhotoLikeItTellsWhoAFaceIs() {
        val me = identity()
        val side = partly(me, 0.42f)
        fun face(photo: Long) = store.faces(listOf(photo)).getValue(photo).single()
        store.taken = { emptyMap() }
        store.save((0 until 8).map { PhotoFaces(100L + it, 1, listOf(newFace(like(me)))) } + (200L..202L).map { PhotoFaces(it, 1, listOf(newFace(like(side)))) })
        FaceWorker.cluster(store, refine = true)
        val id = store.people().first { face(100).personId == it.id }.id
        store.place((200L..202L).map { face(it).id }, id)
        // Months later, from the side again; and somebody else.
        store.save(listOf(PhotoFaces(400, 1, listOf(newFace(like(side)))), PhotoFaces(401, 1, listOf(newFace(identity())))))
        store.taken = { ((100L..107L) + (200L..202L)).associateWith { it * 1000 } + mapOf(400L to 9_000_000_000_000L, 401L to 9_000_000_000_000L) }
        FaceWorker.cluster(store, refine = true)
        assertEquals(id, face(400).personId)
        assertTrue(face(401).personId != id)
    }

    @Test
    fun oneMatchOfSomebodyElseCastsDoubtEverywhereToo() {
        val a = identity()
        val b = identity()
        fun known(id: Long, who: FloatArray, person: Long) = Face(id, id, .4f, .3f, .1f, .15f, .9f, 80, 0f, null, null, person, who)
        val face = known(50, FaceClustering.unit(FloatArray(128) { 0.5f * a[it] + 0.8f * b[it] }), 0).copy(personId = null)
        val likes = Everywhere(listOf(known(1, a, 1), known(2, a, 1), known(3, a, 1), known(4, b, 2))).of(face)
        assertEquals(2L, likes.first().person)
        assertFalse("one photo is not enough to name by", likes.first().sure)
        assertTrue(likes[1].sure)
    }

    @Test
    fun everyFaceThatLeavesAPhotoUnsureCanBeNamed() {
        val me = identity()
        store.save((0 until 8).map { PhotoFaces(100L + it, 1, listOf(newFace(like(me)))) })
        FaceWorker.cluster(store, refine = true)
        val id = store.people().first().id
        // Turned away and not clear: never asked about by itself, but it keeps the photo out of the list.
        store.save(listOf(PhotoFaces(300, 1, listOf(newFace(identity(), yaw = 0.95f, score = 0.62f)))))
        val without = store.without(setOf(id))
        assertEquals(listOf(300L), without.unsure)
        assertTrue(store.nameless().none { n -> n.faces.any { it.photoId == 300L } })
        assertEquals(without.doubts, store.nameless(these = without.doubts.toSet()).flatMap { n -> n.faces.map { it.id } })
        store.placeStrangers(without.doubts)
        assertEquals(listOf(300L), store.without(setOf(id)).sure)
    }

    @Test
    fun oneStrongMatchForSomebodyElseIsEnoughToDoubt() {
        val a = identity()
        val b = identity()
        fun known(id: Long, who: FloatArray, person: Long) = Face(id, id, .4f, .3f, .1f, .15f, .9f, 80, 0f, null, null, person, who)
        val face = known(50, FaceClustering.unit(FloatArray(128) { 0.4f * a[it] + 0.8f * b[it] }), 0).copy(personId = null)
        val taken = (1L..50L).associateWith { it * 1000 }
        assertEquals(1L, SameDay(listOf(known(1, a, 1), known(2, a, 1)), taken).of(face)!!.person)
        assertNull(SameDay(listOf(known(1, a, 1), known(2, a, 1), known(3, b, 2)), taken).of(face))
    }

    @Test
    fun whoTheOwnerSaidIsNobodyOrAlreadyThereIsLeftAlone() {
        val me = identity()
        val side = partly(me, 0.42f)
        fun face(photo: Long) = store.faces(listOf(photo)).getValue(photo).single()
        store.save((0 until 8).map { PhotoFaces(100L + it, 1, listOf(newFace(like(me)))) } + (200L..203L).map { PhotoFaces(it, 1, listOf(newFace(like(side)))) })
        store.taken = { emptyMap() }
        FaceWorker.cluster(store, refine = true)
        val id = store.people().first().id
        store.place(listOf(face(200).id, face(201).id), id)
        store.unplace(listOf(face(202).id, face(203).id))
        store.placeStrangers(listOf(face(202).id), sure = true)
        store.addTo(203, id)
        store.taken = { ((100L..107L) + (200L..203L)).associateWith { it * 1000 } }
        FaceWorker.cluster(store, refine = true)
        assertEquals("said about this face alone", store.strangers(), face(202).personId)
        assertTrue("already in the photo", face(203).personId != id)
        // Said again otherwise, it counts.
        store.place(listOf(face(202).id), id)
        assertEquals(id, face(202).personId)
    }

    @Test
    fun someoneKnownIsTakenOutOfTheStrangers() {
        val me = identity()
        val side = partly(me, 0.42f)
        fun face(photo: Long) = store.faces(listOf(photo)).getValue(photo).single()
        store.save((0 until 8).map { PhotoFaces(100L + it, 1, listOf(newFace(like(me)))) } + (200L..203L).map { PhotoFaces(it, 1, listOf(newFace(like(side)))) } + PhotoFaces(204, 1, listOf(newFace(identity()))))
        store.taken = { emptyMap() }
        FaceWorker.cluster(store, refine = true)
        val id = store.people().first().id
        store.place(listOf(face(200).id, face(201).id), id)
        // A page marked as strangers, with the owner on it.
        store.unplace(listOf(face(202).id))
        store.placeStrangers(listOf(face(202).id, face(204).id))
        store.taken = { ((100L..107L) + (200L..204L)).associateWith { it * 1000 } }
        FaceWorker.cluster(store, refine = true)
        assertEquals(id, face(202).personId)
        assertEquals("a real stranger stays one", store.strangers(), face(204).personId)
        // Marked again by itself, now that it has a name: it is not them.
        store.placeStrangers(listOf(face(202).id))
        FaceWorker.cluster(store, refine = true)
        assertEquals(store.strangers(), face(202).personId)
    }

    @Test
    fun someoneCanBeAddedToAPhotoWithoutAFace() {
        val ids = library(listOf(identity()), listOf(identity()))
        val palak = store.placeNew(store.faces(listOf(ids[0])).getValue(ids[0]).map { it.id }, "Palak")
        store.addTo(ids[1], palak)
        store.addTo(ids[1], palak)
        store.addTo(900, palak)
        assertEquals(setOf(ids[0], ids[1], 900L), store.photosOf(palak).toSet())
        assertEquals(3, store.person(palak)!!.photos)
        assertEquals("no face to show", 1, store.faces(listOf(ids[1])).getValue(ids[1]).size)
        assertTrue(900L !in store.faces(listOf(900L)))
        assertTrue(store.without(setOf(palak)).let { ids[1] !in it.sure && ids[1] !in it.unsure })
        assertEquals("a real face is the cover", ids[0], store.face(store.person(palak)!!.coverFaceId!!)!!.photoId)
        // Read again: still there.
        store.save(listOf(PhotoFaces(ids[1], 99, listOf(newFace(identity())))))
        assertTrue(ids[1] in store.photosOf(palak))
        store.takeFrom(ids[1], palak)
        assertFalse(ids[1] in store.photosOf(palak))
    }

    @Test
    fun aSmallCopyThatWasCutIsNoticed() {
        assertTrue(app.selects.mobile.SmallCopy.sameShape(512, 384, 4032.0 / 3024))
        assertTrue(app.selects.mobile.SmallCopy.sameShape(255, 191, 4032.0 / 3024))
        assertFalse("black bars", app.selects.mobile.SmallCopy.sameShape(160, 120, 6000.0 / 4000))
        assertFalse("cut", app.selects.mobile.SmallCopy.sameShape(376, 504, 2268.0 / 4032))
        assertTrue("not known", app.selects.mobile.SmallCopy.sameShape(512, 512, 0.0))
        assertFalse("the one inside a camera's file", app.selects.mobile.SmallCopy.usable(160, 120, 512, 4.0 / 3))
        assertTrue(app.selects.mobile.SmallCopy.usable(512, 384, 640, 4.0 / 3))
        assertTrue("a small one was asked for", app.selects.mobile.SmallCopy.usable(160, 120, 120, 4.0 / 3))
    }

    @Test
    fun aFaceAtTheEdgeIsInItsPicture() {
        fun face(x: Float, y: Float, w: Float, h: Float) = Face(1, 1, x, y, w, h, .9f, 100, 0f, null, null, null)
        for (f in listOf(face(.7f, .5f, .3f, .4f), face(0f, 0f, .3f, .3f), face(.4f, .6f, .2f, .4f), face(.45f, .4f, .1f, .12f), face(.2f, .1f, .7f, .88f))) for (close in listOf(false, true)) {
            val at = app.selects.mobile.ui.faceSquare(f, 1200, 900, close)
            val x = (f.x + f.w / 2) * 1200
            val y = (f.y + f.h / 2) * 900
            assertTrue("$f $at", at.left >= 0 && at.top >= 0 && at.right <= 1200 && at.bottom <= 900 && at.width() == at.height())
            // The middle of the face is well inside the circle.
            assertTrue("$f $at", kotlin.math.hypot(x - at.exactCenterX(), y - at.exactCenterY()) < at.width() * .2f)
        }
    }

    @Test
    fun theOwnersCoverStaysWhateverIsReadLater() {
        val me = identity()
        val ids = library(listOf(me), listOf(me), listOf(me), listOf(me))
        val id = store.people().single().id
        val automatic = store.face(store.person(id)!!.coverFaceId!!)!!.photoId
        val wanted = ids.first { it != automatic }
        store.setCover(id, wanted)
        fun cover() = store.face(store.person(id)!!.coverFaceId!!)!!.photoId
        assertEquals(wanted, cover())
        FaceWorker.cluster(store, refine = true)
        assertEquals(wanted, cover())
        // Its file went: back to the automatic choice.
        store.forget(listOf(wanted))
        FaceWorker.cluster(store, refine = true)
        store.rename(id, "Me")
        store.setKind(id, null)
        store.moveFace(store.facesOf(id).first().id, id)
        assertTrue(cover() != wanted)
    }

    @Test
    fun aPhotoWithAnUnknownFaceIsNeverSurelyWithoutYou() {
        val me = identity()
        val friend = identity()
        val other = identity()
        val ids = library(
            listOf(me), listOf(me), listOf(me, friend), listOf(me),
            listOf(friend), listOf(friend, other), listOf(friend), listOf(other), listOf(other), listOf(other),
        )
        // The friend with a face nobody could place: it may be the owner from the side.
        store.save(listOf(PhotoFaces(300, 1, listOf(newFace(like(friend)), newFace(partly(me, 0.4f), x = 0.8f))), PhotoFaces(301, 1, emptyList()), PhotoFaces(302, 1, listOf(newFace(null, px = 12)))))
        FaceWorker.cluster(store, refine = true)
        val people = store.peopleIn(ids)
        val meId = people.getValue(ids[0]).single().id
        val friendId = people.getValue(ids[4]).single().id
        val mine = store.without(setOf(meId))
        assertEquals(ids.subList(4, 10).toSet(), mine.sure.toSet())
        assertEquals(listOf(300L), mine.unsure)
        // With the friend chosen too, the photos with either stay.
        assertEquals(ids.subList(7, 10).toSet(), store.without(setOf(meId, friendId)).sure.toSet())
        assertTrue("nobody chosen, nothing offered", store.without(emptySet()).let { it.sure.isEmpty() && it.unsure.isEmpty() })
    }

    @Test
    fun aPasserByDoesNotPutAPhotoInDoubt() {
        val me = identity()
        val friend = identity()
        val ids = library(listOf(me), listOf(me), listOf(me), listOf(friend), listOf(friend), listOf(friend))
        store.save(
            listOf(
                PhotoFaces(300, 1, listOf(newFace(like(friend)), newFace(null, px = 16, x = 0.8f))), // A speck in the background.
                PhotoFaces(301, 1, listOf(newFace(like(friend)), newFace(identity(), px = 30, x = 0.8f))), // Small, and like nobody chosen.
                PhotoFaces(302, 1, listOf(newFace(like(friend)), newFace(partly(me, 0.4f), px = 30, x = 0.8f))), // Small, but it may be the owner.
                PhotoFaces(303, 1, listOf(newFace(like(friend)), newFace(null, px = 60, x = 0.8f))), // Clear, and never identified.
            )
        )
        FaceWorker.cluster(store, refine = true)
        val meId = store.peopleIn(ids).getValue(ids[0]).single().id
        val mine = store.without(setOf(meId))
        assertTrue(mine.sure.containsAll(listOf(300L, 301L)))
        assertEquals(listOf(302L, 303L), mine.unsure.sorted())
    }

    @Test
    fun namingAFaceSettlesItAndUndoBringsItBack() {
        val me = identity()
        val friend = identity()
        val ids = library(listOf(me), listOf(me), listOf(me), listOf(friend), listOf(friend), listOf(friend))
        store.save(listOf(PhotoFaces(300, 1, listOf(newFace(like(friend)), newFace(partly(me, 0.4f), x = 0.8f))), PhotoFaces(301, 1, listOf(newFace(identity())))))
        FaceWorker.cluster(store, refine = true)
        val meId = store.peopleIn(ids).getValue(ids[0]).single().id
        val asked = store.nameless(worthAsking = false)
        assertEquals(listOf(300L, 301L), asked.map { it.faces.single().photoId })
        // The friend is in that photo already, so only the owner is a guess.
        assertEquals(listOf(meId), asked[0].likely.map { it.first })
        store.place(asked[0].faces.map { it.id }, meId)
        store.placeStrangers(asked[1].faces.map { it.id })
        assertTrue(store.nameless(worthAsking = false).isEmpty())
        assertTrue(300L in store.photosOf(meId))
        FaceWorker.cluster(store, refine = true)
        assertTrue("the owner's word stands", 300L in store.photosOf(meId))
        assertEquals(listOf(301L), store.without(setOf(meId)).sure.filter { it >= 300 })
        // More strangers share the one entry.
        store.save(listOf(PhotoFaces(302, 1, listOf(newFace(identity())))))
        FaceWorker.cluster(store, refine = true)
        store.placeStrangers(store.nameless(worthAsking = false).flatMap { n -> n.faces.map { it.id } })
        assertEquals(listOf("Strangers" to 2), store.hiddenPeople().map { it.name to it.faces })
        store.unplace(asked[0].faces.map { it.id })
        assertEquals(listOf(300L), store.nameless(worthAsking = false).map { it.faces.single().photoId })
    }

    @Test
    fun someoneNewIsShownAfterOneFace() {
        library(listOf(identity()), listOf(identity()))
        val face = store.nameless(worthAsking = false).first().faces.single()
        val id = store.placeNew(listOf(face.id), " Asha ")
        assertEquals(listOf("Asha"), store.people().map { it.name })
        assertEquals(listOf(face.photoId), store.photosOf(id))
    }

    @Test
    fun anOddFaceGivenToSomeoneDoesNotSplitThem() {
        val friend = identity()
        val other = identity()
        val ids = library(listOf(friend), listOf(friend), listOf(friend), listOf(friend), listOf(other), listOf(other), listOf(other))
        val friendId = store.peopleIn(ids).getValue(ids[0]).single().id
        store.rename(friendId, "Palak")
        // Their face from the side: nothing like the others.
        store.save(listOf(PhotoFaces(300, 1, listOf(newFace(identity())))))
        FaceWorker.cluster(store, refine = true)
        store.moveFace(store.faces(listOf(300)).getValue(300).single().id, friendId)
        repeat(2) { FaceWorker.cluster(store, refine = true) }
        assertEquals((ids.take(4) + 300L).toSet(), store.photosOf(friendId).toSet())
        assertEquals(2, store.people().size)
    }

    @Test
    fun aFaceThatIsNotThemNeverJoinsThemByItself() {
        val friend = identity()
        val ids = library(listOf(friend), listOf(friend), listOf(friend), listOf(friend))
        val id = store.peopleIn(ids).getValue(ids[0]).single().id
        store.rename(id, "Palak")
        // A sister: alike enough to be taken for her.
        store.save(listOf(PhotoFaces(300, 1, listOf(newFace(like(friend))))))
        val face = store.faces(listOf(300)).getValue(300).single().id
        store.refuse(listOf(face), id)
        FaceWorker.cluster(store, refine = false)
        repeat(2) { FaceWorker.cluster(store, refine = true) }
        assertEquals(ids.toSet(), store.photosOf(id).toSet())
        val asked = store.nameless(worthAsking = false).single()
        assertEquals(300L, asked.faces.single().photoId)
        assertTrue("and it is not asked again", asked.likely.none { it.first == id })
        assertEquals("the owner said it is not her", listOf(300L), store.without(setOf(id)).sure)
        // The owner may change their mind.
        store.place(listOf(face), id)
        FaceWorker.cluster(store, refine = true)
        assertTrue(300L in store.photosOf(id))
    }

    @Test
    fun strangersDrawNobodyIn() {
        val waiter = identity()
        library(listOf(waiter), listOf(identity()), listOf(identity()))
        store.placeStrangers(store.nameless(worthAsking = false).flatMap { n -> n.faces.map { it.id } })
        store.save(listOf(PhotoFaces(300, 1, listOf(newFace(like(waiter))))))
        FaceWorker.cluster(store, refine = false)
        FaceWorker.cluster(store, refine = true)
        assertEquals(3, store.hiddenPeople().single().faces)
        assertEquals(listOf(300L), store.nameless(worthAsking = false).map { it.faces.single().photoId })
        // Shown again, they are asked about again.
        store.showAgain(store.hiddenPeople().single().id)
        assertTrue(store.hiddenPeople().isEmpty())
        assertTrue(store.people().isEmpty())
        assertEquals(4, store.nameless(worthAsking = false).sumOf { it.faces.size })
    }

    @Test
    fun undoingSomeoneNewTakesThemAway() {
        library(listOf(identity()), listOf(identity()))
        val face = store.nameless(worthAsking = false).first().faces.single()
        val id = store.placeNew(listOf(face.id), "Asha")
        store.unplace(listOf(face.id), added = id)
        assertTrue(store.people().isEmpty())
        assertEquals(2, store.nameless(worthAsking = false).size)
    }

    @Test
    fun aBlurredFriendKeepsAPhotoOutOfOnlyStrangers() {
        library(listOf(identity()), listOf(identity()))
        store.save(listOf(PhotoFaces(300, 1, listOf(newFace(identity()), newFace(null, px = 100, x = 0.8f))), PhotoFaces(301, 1, listOf(newFace(identity()), newFace(null, px = 16, x = 0.8f)))))
        store.placeStrangers(store.nameless(worthAsking = false).flatMap { n -> n.faces.map { it.id } })
        assertTrue(301L in store.strangerPhotos())
        assertFalse(300L in store.strangerPhotos())
    }

    @Test
    fun oneDoubtfulFaceKeepsTheSamePersonsOtherPhotoInDoubt() {
        val me = identity()
        val ids = library(listOf(me), listOf(me), listOf(me))
        val meId = store.peopleIn(ids).getValue(ids[0]).single().id
        val someone = identity()
        store.save(listOf(PhotoFaces(300, 1, listOf(newFace(partly(me, 0.3f)))), PhotoFaces(301, 1, listOf(newFace(someone)))))
        assertEquals("on its own it is someone else", listOf(301L), store.without(setOf(meId)).sure)
        val two = store.faces(listOf(300, 301)).values.flatten().map { it.id }
        store.writableDatabase.execSQL("INSERT INTO people(id) VALUES(900)")
        store.writableDatabase.execSQL("UPDATE faces SET person_id=900 WHERE id IN (${two.joinToString(",")})")
        assertEquals(listOf(300L, 301L), store.without(setOf(meId)).unsure.sorted())
    }

    @Test(expected = IllegalStateException::class)
    fun namingSomeoneWhoIsGoneIsNotLostSilently() {
        library(listOf(identity()))
        store.place(store.nameless(worthAsking = false).flatMap { n -> n.faces.map { it.id } }, 999)
    }

    @Test
    fun aBlurredFaceBehindSomeoneIsInTheBackground() {
        val me = identity()
        val friend = identity()
        val ids = library(listOf(me), listOf(me), listOf(me), listOf(friend), listOf(friend), listOf(friend))
        val meId = store.peopleIn(ids).getValue(ids[0]).single().id
        store.save(
            listOf(
                PhotoFaces(300, 1, listOf(newFace(like(friend), px = 200), newFace(null, px = 60, x = 0.8f))), // Far behind the friend.
                PhotoFaces(301, 1, listOf(newFace(like(friend), px = 90), newFace(null, px = 60, x = 0.8f))), // Beside the friend.
                PhotoFaces(302, 1, listOf(newFace(like(friend), px = 400), newFace(null, px = 150, x = 0.8f))), // Too big to overlook.
                PhotoFaces(303, 1, listOf(newFace(like(friend), px = 200), newFace(partly(me, 0.4f), px = 60, x = 0.8f))), // Behind, but it may be the owner.
            )
        )
        FaceWorker.cluster(store, refine = true)
        val mine = store.without(setOf(meId))
        assertTrue(300L in mine.sure)
        assertEquals(listOf(301L, 302L, 303L), mine.unsure.sorted())
    }

    @Test
    fun manyStacksJoinAtOnceAndComeApartAgain() {
        val me = identity()
        val ids = library(listOf(me), listOf(me), listOf(me), listOf(me))
        val meId = store.peopleIn(ids).getValue(ids[0]).single().id
        store.rename(meId, "Me")
        // The same person years earlier, twice, and somebody else.
        val young = partly(me, 0.5f)
        val bearded = partly(me, 0.5f)
        var at = 400L
        for (look in listOf(young, bearded, identity())) store.save(List(3) { PhotoFaces(at++, 1, listOf(newFace(like(look)))) })
        FaceWorker.cluster(store, refine = true)
        assertEquals(4, store.people().size)
        val mine = store.nameless(worthAsking = false).filter { n -> n.stack != null && n.likely.any { it.first == meId } }.map { it.stack!! }
        assertEquals("both, and not the stranger", 2, mine.size)
        val before = store.people()
        val joined = store.join(mine, meId)
        assertEquals(10, store.photosOf(meId).size)
        assertEquals(2, store.people().size)
        store.unjoin(joined)
        assertEquals(before, store.people())
        assertEquals(4, store.photosOf(meId).size)
        store.join(mine, meId)
        repeat(2) { FaceWorker.cluster(store, refine = true) }
        assertEquals("they stay together", 10, store.photosOf(meId).size)
        assertTrue(store.nameless(worthAsking = false).none { n -> n.stack != null && n.likely.any { it.first == meId } })
    }

    @Test
    fun aStackThatIsNotThemIsNotAskedAgain() {
        val me = identity()
        val ids = library(listOf(me), listOf(me), listOf(me), listOf(me))
        val meId = store.peopleIn(ids).getValue(ids[0]).single().id
        val sister = partly(me, 0.5f)
        store.save(List(3) { PhotoFaces(400L + it, 1, listOf(newFace(like(sister)))) })
        FaceWorker.cluster(store, refine = true)
        val stack = store.nameless(worthAsking = false).single { it.stack != null }.stack!!
        store.notSame(stack, meId)
        assertTrue(store.nameless(worthAsking = false).none { it.stack != null })
        store.maybeSame(stack, meId)
        assertEquals(stack, store.nameless(worthAsking = false).single { it.stack != null }.stack)
    }
}
