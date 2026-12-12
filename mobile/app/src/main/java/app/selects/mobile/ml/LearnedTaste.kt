package app.selects.mobile.ml

import app.selects.mobile.PhotoSignals
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The owner's own taste, learned on the phone from the photos they tap as liked and, more
 * weakly, from their reject / Add to Best / Remove from Best decisions.
 *
 * A Bradley-Terry (logistic) preference over the features the app already has for every photo:
 * the SigLIP image embedding plus a few scalars (consumer aesthetics, composition, technical
 * quality, people, the owner). P(a preferred to b) = sigmoid(w . (f(a) - f(b))), fitted with strong
 * L2 regularisation so a handful of answers moves it only a little. One weight vector per owner
 * (not per trip), kept in a small file. Scores are only compared within a trip, as ranks.
 */
object LearnedTaste {
    /** Scalars appended to the embedding (see [features]). */
    const val EXTRA = 5
    /** No influence on Best below this many answers (a like gives two); at most [MAX_WEIGHT], from [FULL_AT] on. */
    const val MIN_LABELS = 20
    const val FULL_AT = 100
    const val MAX_WEIGHT = 0.35
    /** A decision counts as a quarter of an answer towards the ramp. */
    const val WEAK_SHARE = 0.25
    /** L2 strength (sum-of-losses form): with few answers the weights stay small. */
    const val LAMBDA = 2.0
    const val STEPS = 300

    /** One preference: [winner] over [loser], or a tie ([tie]: "Both" or "Neither"). */
    data class Label(val winner: Long, val loser: Long, val weight: Double = 1.0, val tie: Boolean = false,
        /** Answers given on one screen share this; 0 when it is not known (older answers). */
        val screen: Long = 0)

    /** A fitted preference. [answers] strong comparisons, [decisions] weak pairs it was fitted on. */
    class Model(val w: FloatArray, val answers: Int, val decisions: Int, val proof: Proof = PROVED) {
        /**
         * Share of keepability the learned score takes: 0 below [MIN_LABELS] answers, and only as
         * much as it has proved ([Proof.trust]). Taps that follow no taste change nothing.
         */
        val weight: Double
            get() = ramp(answers + WEAK_SHARE * decisions) * proof.trust

        fun score(x: FloatArray): Double {
            if (x.size != w.size) return Double.NaN
            var dot = 0.0
            for (i in w.indices) dot += w[i] * x[i]
            return dot
        }

        fun score(s: PhotoSignals?): Double? = s?.let(::features)?.let(::score)?.takeIf { it.isFinite() }
    }

    /** Of [asked] choices the owner made on screens the model had not seen, it would have made [right] as they did. */
    data class Proof(val right: Int, val asked: Int) {
        /** 0 for guessing, 1 from about 8 in 10. A few choices prove little, so they count towards guessing. */
        val trust: Double
            get() = (((right + DOUBT / 2) / (asked + DOUBT) - 0.5) / 0.3).coerceIn(0.0, 1.0)
    }

    private const val DOUBT = 20.0
    internal val PROVED = Proof(1000, 1000)
    private const val FOLDS = 5

    /**
     * Holds back a fifth of the screens at a time, learns from the rest and lets the model choose on
     * those held back. Photos that were compared with each other belong to one screen. The first
     * [strong] labels are answers; the rest are decisions, which take part in learning as they do in
     * the model itself, except those about a photo that is held back.
     */
    internal fun prove(pairs: List<Pair<FloatArray, FloatArray>>, labels: List<Label>, strong: Int = labels.size): Proof {
        val answers = labels.take(strong)
        val root = HashMap<Long, Long>()
        fun find(id: Long): Long {
            var r = id
            while (true) r = root[r]?.takeIf { it != r } ?: return r
        }
        answers.forEach {
            root[find(it.winner)] = find(it.loser)
            // Below zero, so a screen is never taken for a photo.
            if (it.screen != 0L) root[find(it.winner)] = find(-it.screen)
        }
        val screens = answers.map { find(it.winner) }
        val fold = screens.distinct().withIndex().associate { (i, s) -> s to i % FOLDS }
        if (fold.size < 3) return Proof(0, 0)
        var right = 0
        var asked = 0
        for (f in 0 until FOLDS) {
            val (held, others) = answers.indices.partition { fold[screens[it]] == f }
            if (held.isEmpty() || others.isEmpty()) continue
            val hidden = held.flatMapTo(HashSet()) { listOf(labels[it].winner, labels[it].loser) }
            val kept = others + (strong until labels.size).filter { labels[it].winner !in hidden && labels[it].loser !in hidden }
            val w = fit(kept.map(pairs::get), kept.map(labels::get)) ?: continue
            for (i in held) if (!labels[i].tie) {
                var z = 0.0
                for (j in w.indices) z += w[j] * (pairs[i].first[j] - pairs[i].second[j])
                asked++
                if (z > 0) right++
            }
        }
        return Proof(right, asked)
    }

    /** 0 below [MIN_LABELS], rising linearly to [MAX_WEIGHT] at [FULL_AT] labels. */
    fun ramp(labels: Double): Double {
        if (labels < MIN_LABELS) return 0.0
        return MAX_WEIGHT * min(1.0, (labels - MIN_LABELS / 2.0) / (FULL_AT - MIN_LABELS / 2.0))
    }

    /** Embedding (unit length) plus scaled scalars; null without an embedding. */
    fun features(s: PhotoSignals): FloatArray? {
        val e = s.embedding ?: return null
        val out = FloatArray(e.size + EXTRA)
        System.arraycopy(e, 0, out, 0, e.size)
        fun f(v: Float?) = v?.takeIf { it.isFinite() } ?: 0f
        out[e.size] = 0.1f * f(s.aes).coerceIn(-3f, 3f)
        out[e.size + 1] = 0.1f * f(s.comp).coerceIn(-3f, 3f)
        out[e.size + 2] = 0.3f * ((s.quality?.takeIf { it.isFinite() } ?: 0.5f) - 0.5f)
        out[e.size + 3] = if ((s.faces ?: 0) > 0 || s.has("people") || s.has("group") || s.has("selfie")) 0.2f else 0f
        out[e.size + 4] = if (s.hasMe == true) 0.2f else 0f
        return out
    }

    /**
     * Fits w by gradient descent on the regularised logistic loss
     * sum_i weight_i * CE(target_i, sigmoid(w . (a_i - b_i))) + LAMBDA / 2 * |w|^2,
     * target 1 for a preference, 0.5 for a tie. Convex; [STEPS] full-batch steps with a step
     * size from the loss's smoothness bound converge well for a few hundred labels.
     */
    fun fit(pairs: List<Pair<FloatArray, FloatArray>>, labels: List<Label>, lambda: Double = LAMBDA, steps: Int = STEPS): FloatArray? {
        require(pairs.size == labels.size)
        if (pairs.isEmpty()) return null
        val dim = pairs[0].first.size
        val d = pairs.map { (a, b) -> DoubleArray(dim) { (a[it] - b[it]).toDouble() } }
        val target = DoubleArray(labels.size) { if (labels[it].tie) 0.5 else 1.0 }
        val weight = DoubleArray(labels.size) { labels[it].weight.coerceAtLeast(0.0) }
        var smooth = lambda
        for (i in d.indices) smooth += 0.25 * weight[i] * d[i].sumOf { it * it }
        val step = 1.0 / smooth
        val w = DoubleArray(dim)
        val grad = DoubleArray(dim)
        repeat(steps) {
            for (j in 0 until dim) grad[j] = lambda * w[j]
            for (i in d.indices) {
                val di = d[i]
                var z = 0.0
                for (j in 0 until dim) z += w[j] * di[j]
                val g = weight[i] * (sigmoid(z) - target[i])
                if (g != 0.0) for (j in 0 until dim) grad[j] += g * di[j]
            }
            for (j in 0 until dim) w[j] -= step * grad[j]
        }
        return FloatArray(dim) { w[it].toFloat() }
    }

    /** Mean loss of [w] on the labels, for checks. */
    fun loss(w: FloatArray, pairs: List<Pair<FloatArray, FloatArray>>, labels: List<Label>): Double =
        pairs.indices.sumOf { i ->
            var z = 0.0
            for (j in w.indices) z += w[j] * (pairs[i].first[j] - pairs[i].second[j])
            val p = sigmoid(z).coerceIn(1e-9, 1 - 1e-9)
            val t = if (labels[i].tie) 0.5 else 1.0
            -(t * ln(p) + (1 - t) * ln(1 - p))
        } / pairs.size.coerceAtLeast(1)

    private fun sigmoid(z: Double) = if (z >= 0) 1 / (1 + exp(-z)) else exp(z).let { it / (1 + it) }

    /**
     * Fits from labels, looking up features by photo id. Labels whose photos have no features
     * are skipped. [answers] counts the strong labels (the ramp), the rest are decisions.
     */
    fun train(strong: List<Label>, weak: List<Label>, featuresOf: (Long) -> FloatArray?): Model? {
        val used = ArrayList<Label>()
        val pairs = ArrayList<Pair<FloatArray, FloatArray>>()
        var answers = 0
        var decisions = 0
        for ((list, isStrong) in listOf(strong to true, weak to false)) for (l in list) {
            val a = featuresOf(l.winner) ?: continue
            val b = featuresOf(l.loser) ?: continue
            if (a.size != b.size || (pairs.isNotEmpty() && a.size != pairs[0].first.size)) continue
            used += l
            pairs += a to b
            if (isStrong) answers++ else decisions++
        }
        val w = fit(pairs, used) ?: return null
        return Model(w, answers, decisions, prove(pairs, used, answers))
    }

    // ---- Persistence: one file of weights, one of answers -------------------------------------

    private const val MAGIC = 0x5441_5354 // "TAST"
    /** 2: says how well it knows the owner. An older file is learned again from the answers. */
    private const val VERSION = 2

    fun save(file: File, model: Model) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(VERSION)
            out.writeInt(model.answers)
            out.writeInt(model.decisions)
            out.writeInt(model.proof.right)
            out.writeInt(model.proof.asked)
            out.writeInt(model.w.size)
            model.w.forEach(out::writeFloat)
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    fun load(file: File): Model? =
        runCatching {
            DataInputStream(file.inputStream().buffered()).use { input ->
                if (input.readInt() != MAGIC || input.readInt() != VERSION) return@use null
                val answers = input.readInt()
                val decisions = input.readInt()
                val proof = Proof(input.readInt(), input.readInt())
                val n = input.readInt()
                if (n !in 1..100_000) return@use null
                Model(FloatArray(n) { input.readFloat() }, answers, decisions, proof)
            }
        }.getOrNull()

    /** Answers, one per line: winner, loser, tie (0/1), weight, screen. */
    fun appendAnswers(file: File, labels: List<Label>) {
        if (labels.isEmpty()) return
        file.parentFile?.mkdirs()
        file.appendText(lines(labels))
    }

    fun writeAnswers(file: File, labels: List<Label>) {
        if (labels.isEmpty()) file.delete()
        else {
            file.parentFile?.mkdirs()
            app.selects.mobile.JobLog.writeWhole(file, lines(labels))
        }
    }

    private fun lines(labels: List<Label>) = labels.joinToString("") { "${it.winner}\t${it.loser}\t${if (it.tie) 1 else 0}\t${it.weight}\t${it.screen}\n" }

    fun readAnswers(file: File): List<Label> =
        if (!file.isFile) emptyList()
        else
            file.readLines().mapNotNull { line ->
                val p = line.split('\t')
                if (p.size < 4) return@mapNotNull null
                val a = p[0].toLongOrNull() ?: return@mapNotNull null
                val b = p[1].toLongOrNull() ?: return@mapNotNull null
                Label(a, b, p[3].toDoubleOrNull() ?: 1.0, p[2] == "1", p.getOrNull(4)?.toLongOrNull() ?: 0)
            }

    /** Cosine between two vectors, for tests and checks. */
    fun cosine(a: FloatArray, b: FloatArray): Double {
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        return if (na == 0.0 || nb == 0.0) 0.0 else dot / sqrt(na * nb)
    }
}
