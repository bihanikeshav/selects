package app.selects.mobile

import app.selects.mobile.TripFixture.HOUR
import app.selects.mobile.TripFixture.MIN
import app.selects.mobile.TripFixture.photo
import app.selects.mobile.TripFixture.start
import app.selects.mobile.TripFixture.utc
import app.selects.mobile.ml.LearnedTaste
import java.io.File
import java.nio.file.Files
import java.util.Random
import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Test
import app.selects.mobile.db.Photo
import app.selects.mobile.cull.BestMarks
import app.selects.mobile.cull.Culling
import app.selects.mobile.cull.PhotoSignals
import app.selects.mobile.cull.Pile
import app.selects.mobile.cull.TasteBlend
import app.selects.mobile.cull.TasteTeacher

class LearnedTasteTest {
    private fun unit(r: Random, dim: Int): FloatArray {
        val v = FloatArray(dim) { r.nextGaussian().toFloat() }
        val n = sqrt(v.fold(0f) { a, x -> a + x * x })
        return FloatArray(dim) { v[it] / n }
    }

    private fun dot(a: FloatArray, b: FloatArray) = a.indices.sumOf { (a[it] * b[it]).toDouble() }

    @Test
    fun recoversAPlantedPreferenceDirection() {
        val r = Random(7)
        val dim = 48
        val planted = unit(r, dim)
        val photos = (0 until 200).map { unit(r, dim) }
        // 400 answers: the photo further along the planted direction wins, with 10% noise.
        val labels = ArrayList<LearnedTaste.Label>()
        val pairs = ArrayList<Pair<FloatArray, FloatArray>>()
        repeat(400) {
            val a = r.nextInt(photos.size)
            var b = r.nextInt(photos.size)
            while (b == a) b = r.nextInt(photos.size)
            var aWins = dot(photos[a], planted) > dot(photos[b], planted)
            if (r.nextDouble() < 0.1) aWins = !aWins
            val (w, l) = if (aWins) a to b else b to a
            labels += LearnedTaste.Label(w.toLong(), l.toLong())
            pairs += photos[w] to photos[l]
        }
        val w = LearnedTaste.fit(pairs, labels)!!
        assertTrue("cosine ${LearnedTaste.cosine(w, planted)}", LearnedTaste.cosine(w, planted) > 0.8)
        // Held-out pairs ranked the planted way.
        var right = 0
        val trials = 400
        repeat(trials) {
            val a = unit(r, dim)
            val b = unit(r, dim)
            if ((dot(a, w) > dot(b, w)) == (dot(a, planted) > dot(b, planted))) right++
        }
        assertTrue("held-out $right/$trials cosine ${LearnedTaste.cosine(w, planted)}", right > trials * 0.75)
        // Strong regularisation: three answers barely move the weights.
        val few = LearnedTaste.fit(pairs.take(3), labels.take(3))!!
        assertTrue(sqrt(few.fold(0.0) { a, x -> a + x * x }) < sqrt(w.fold(0.0) { a, x -> a + x * x }))
    }

    @Test
    fun tiesPullScoresTogether() {
        val a = floatArrayOf(1f, 0f)
        val b = floatArrayOf(0f, 1f)
        val w = LearnedTaste.fit(List(20) { a to b }, List(20) { LearnedTaste.Label(1, 2, tie = true) })!!
        assertEquals(dot(a, w), dot(b, w), 1e-6)
    }

    @Test
    fun weightRampsWithLabels() {
        assertEquals(0.0, LearnedTaste.ramp(0.0), 0.0)
        assertEquals(0.0, LearnedTaste.ramp(19.0), 0.0)
        assertTrue(LearnedTaste.ramp(20.0) > 0.0)
        assertTrue(LearnedTaste.ramp(20.0) < LearnedTaste.ramp(60.0))
        assertEquals(LearnedTaste.MAX_WEIGHT, LearnedTaste.ramp(100.0), 1e-9)
        assertEquals(LearnedTaste.MAX_WEIGHT, LearnedTaste.ramp(500.0), 1e-9)
        // Decisions count a quarter each.
        assertEquals(0.0, LearnedTaste.Model(FloatArray(2), 15, 16).weight, 0.0)
        assertTrue(LearnedTaste.Model(FloatArray(2), 15, 24).weight > 0.0)
    }

    @Test
    fun modelAndAnswersSurviveARoundTrip() {
        val dir = Files.createTempDirectory("taste").toFile()
        val model = LearnedTaste.Model(floatArrayOf(0.5f, -1.25f, 3f, 0f), 23, 7, LearnedTaste.Proof(30, 40))
        val file = File(dir, "learned.bin")
        LearnedTaste.save(file, model)
        val back = LearnedTaste.load(file)!!
        assertArrayEquals(model.w, back.w, 0f)
        assertEquals(23, back.answers)
        assertEquals(7, back.decisions)
        assertEquals(LearnedTaste.Proof(30, 40), back.proof)
        assertEquals(model.weight, back.weight, 0.0)
        assertNull(LearnedTaste.load(File(dir, "missing.bin")))
        File(dir, "junk.bin").writeText("not a model")
        assertNull(LearnedTaste.load(File(dir, "junk.bin")))

        val answers = File(dir, "answers.tsv")
        LearnedTaste.appendAnswers(answers, listOf(LearnedTaste.Label(1, 2), LearnedTaste.Label(3, 4, 0.5, tie = true)))
        LearnedTaste.appendAnswers(answers, listOf(LearnedTaste.Label(5, 6, 0.25, tie = true)))
        assertEquals(listOf(LearnedTaste.Label(1, 2), LearnedTaste.Label(3, 4, 0.5, tie = true), LearnedTaste.Label(5, 6, 0.25, tie = true)), LearnedTaste.readAnswers(answers))
        dir.deleteRecursively()
    }

    // ---- In selection -------------------------------------------------------------------------

    /** 120 photos over four places, each with an embedding along one of 16 axes. */
    private fun trip(): Pair<List<Photo>, Map<Long, PhotoSignals>> {
        val photos = (0 until 120).map { i ->
            photo(1L + i, start + (i / 30) * 24 * HOUR + (i % 30) * 20 * MIN, detail = 0.02 + (i * 37 % 50) / 1000.0, lat = 25.0 + (i / 30) * 0.5, lon = 32.0)
        }
        val signals = photos.associate { p ->
            p.id to PhotoSignals(aesthetic = 4f + (p.id * 13 % 7).toFloat() / 2, embedding = TripFixture.embedding((p.id % 16).toInt()), tags = mapOf("landscape" to 0.8f))
        }
        return photos to signals
    }

    private fun best(photos: List<Photo>, signals: Map<Long, PhotoSignals>, taste: TasteBlend?, marks: BestMarks = BestMarks()) =
        Culling.trip(photos, signals, zone = utc, marks = marks, taste = taste).verdicts.filter { it.pile == Pile.BEST }.map { it.photo.id }.toSet()

    @Test
    fun zeroLabelsLeaveBestUnchanged() {
        val (photos, signals) = trip()
        val plain = best(photos, signals, null)
        // No answers: the model has weight 0 and the blend is dropped.
        val untrained = LearnedTaste.Model(FloatArray(16 + LearnedTaste.EXTRA) { 1f }, 0, 0)
        assertNull(TasteTeacher.blend(untrained, photos, signals))
        assertEquals(plain, best(photos, signals, TasteBlend(photos.associate { it.id to it.id.toDouble() }, 0.0)))
        // Nine answers are still not enough.
        assertNull(TasteTeacher.blend(LearnedTaste.Model(untrained.w, 9, 0), photos, signals))
    }

    @Test
    fun aLearnedTasteMovesBestButNotTheOwnersDecisionsOrVariety() {
        val (photos, signals) = trip()
        val plain = best(photos, signals, null)
        // The owner loves axis 3 and nothing else.
        val w = FloatArray(16 + LearnedTaste.EXTRA).also { it[3] = 5f }
        val model = LearnedTaste.Model(w, 100, 0)
        val blend = TasteTeacher.blend(model, photos, signals)!!
        assertEquals(LearnedTaste.MAX_WEIGHT, blend.weight, 1e-9)
        val taught = best(photos, signals, blend)
        assertNotEquals(plain, taught)
        assertTrue(taught.count { it % 16 == 3L } > plain.count { it % 16 == 3L })
        // Forced keeps and rejects still win; every place still has picks and none dominates.
        val loved = photos.first { it.id % 16 == 3L && it.id in taught }
        val added = photos.first { it.id !in taught }
        val marked = photos.map { if (it.id == loved.id) it.copy(decision = "reject") else it }
        val withDecisions = best(marked, signals, blend, BestMarks(added = setOf(added.id)))
        assertFalse(loved.id in withDecisions)
        assertTrue(added.id in withDecisions)
        val perPlace = photos.filter { it.id in taught }.groupingBy { it.latitude }.eachCount()
        assertEquals(4, perPlace.size)
        assertTrue(perPlace.values.all { it <= maxOf(3, kotlin.math.ceil(0.35 * taught.size).toInt() + 1) })
    }

    @Test
    fun learnedScoresComeFromTheEmbedding() {
        val (photos, signals) = trip()
        val w = FloatArray(16 + LearnedTaste.EXTRA).also { it[5] = 1f }
        val model = LearnedTaste.Model(w, 20, 0)
        val top = photos.maxBy { model.score(signals[it.id])!! }
        assertEquals(5L, top.id % 16)
        assertNull(model.score(PhotoSignals()))
    }

    /** 24 screens of six looks: the two further along [direction] are liked, or any two when it is null. */
    private fun screens(seed: Long, direction: FloatArray?): Pair<List<LearnedTaste.Label>, (Long) -> FloatArray?> {
        val r = Random(seed)
        val looks = HashMap<Long, FloatArray>()
        val labels = ArrayList<LearnedTaste.Label>()
        repeat(24) { s ->
            val ids = (0 until 6).map { s * 10L + it }.onEach { looks[it] = unit(r, 24) }
            val order = if (direction == null) ids.shuffled(r) else ids.sortedByDescending { dot(looks.getValue(it), direction) }
            for (liked in order.take(2)) for (passed in order.drop(2).shuffled(r).take(2)) labels += LearnedTaste.Label(liked, passed, 0.75)
        }
        return labels to { looks[it] }
    }

    @Test
    fun tapsThatFollowNoTasteBarelyCount() {
        val (clear, clearLooks) = screens(1, unit(Random(99), 24))
        val taught = LearnedTaste.train(clear, emptyList(), clearLooks)!!
        assertTrue("${taught.proof}", taught.proof.right > 0.7 * taught.proof.asked)
        assertTrue("weight ${taught.weight}", taught.weight > 0.2)
        val random = (1L..8L).map { seed -> screens(seed, null).let { (labels, looks) -> LearnedTaste.train(labels, emptyList(), looks)!!.weight } }
        assertTrue("weights $random", random.average() < 0.06)
    }

    @Test
    fun fewScreensProveNothing() {
        val (labels, looks) = screens(1, unit(Random(99), 24))
        assertEquals(0.0, LearnedTaste.train(labels.take(8), emptyList(), looks)!!.proof.trust, 0.0)
    }

    @Test
    fun theProofKeepsAScreenWholeAndLearnsAsTheModelDoes() {
        val (labels, looks) = screens(1, unit(Random(99), 24))
        fun pairs(l: List<LearnedTaste.Label>) = l.map { looks(it.winner)!! to looks(it.loser)!! }
        // One screen's likes compared with different photos: without its number it would pass for two.
        val halves = listOf(LearnedTaste.Label(0, 1), LearnedTaste.Label(2, 3), LearnedTaste.Label(10, 11), LearnedTaste.Label(12, 13))
        assertTrue(LearnedTaste.prove(pairs(halves), halves).asked > 0)
        val whole = halves.map { it.copy(screen = if (it.winner < 10) 1 else 11) }
        assertEquals("two screens prove nothing", 0, LearnedTaste.prove(pairs(whole), whole).asked)
        // Decisions that say the opposite of the answers spoil the model, and the proof shows it.
        val against = labels.map { LearnedTaste.Label(it.loser + 1000, it.winner + 1000, 4.0) }
        val mixed = LearnedTaste.train(labels, against) { looks(if (it >= 1000) it - 1000 else it) }!!
        val clean = LearnedTaste.train(labels, emptyList(), looks)!!
        assertTrue("${mixed.proof} ${clean.proof}", mixed.proof.right < clean.proof.right)
    }
}
