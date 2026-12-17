package app.selects.mobile.cull

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import app.selects.mobile.db.Photo

/**
 * Which of a trip's best photos stands for the trip: the first picture on its card and page. A view
 * or a good portrait that is sharp, well composed and level. Soft frames, close-ups and food come
 * last however artistic they are: a blurred cover reads as a mistake (owner feedback).
 */
object Covers {
    /** This many leading candidates have their horizon measured. */
    const val MEASURED = 8
    /**
     * A lean between these, in degrees, looks like a slip of the hand. On real photos, buildings
     * seen from the side and slopes read as 6 degrees and more without being crooked.
     */
    private const val LEAN = 2.0
    private const val STEEP = 5.5

    /**
     * The best picture of 95 in 100 days out is more beautiful than this (SigLIP's aesthetic score,
     * 1 to 10; the middle of 18,000 photos is 4.8). A trip without one has nothing fit for a cover.
     */
    private const val FINE = 5.1f
    private const val CLEARLY = 0.25f

    /**
     * [covers] with a view from the [way] there in front, when the trip itself has no fine picture: the
     * clouds from the plane stand for two days of errands better than the best of their photos.
     */
    fun withView(covers: List<Photo>, way: List<Photo>, signals: Map<Long, PhotoSignals>): List<Photo> {
        fun beauty(p: Photo) = signals[p.id]?.aesthetic ?: 0f
        val top = covers.firstOrNull()?.let(::beauty) ?: 0f
        // Not judged yet, or good enough.
        if (covers.isNotEmpty() && (top <= 0f || covers.maxOf(::beauty) >= FINE)) return covers
        val view =
            way.filter { p -> signals[p.id]?.let { s -> maxOf(s.tags["landscape"] ?: 0f, s.tags["city"] ?: 0f) >= 0.3f && !s.notATripPhoto && !Selection.soft(p, s) } == true && p.decision != "reject" && beauty(p) >= maxOf(FINE, top + CLEARLY) }
                .maxByOrNull(::beauty) ?: return covers
        return listOf(view) + covers
    }

    fun rank(best: List<Verdict>, signals: Map<Long, PhotoSignals>, tilt: Map<Long, Double> = emptyMap()): List<Photo> {
        if (best.isEmpty()) return emptyList()
        val sig = best.map { signals[it.photo.id] }
        fun values(of: (PhotoSignals) -> Float?) = Selection.ranks(DoubleArray(best.size) { i -> sig[i]?.let(of)?.toDouble()?.takeIf { it.isFinite() } ?: Double.NaN })
        val taste = values { it.taste }
        val aes = values { it.aes ?: it.aesthetic }
        val comp = values { it.comp }
        val sharp = Selection.ranks(DoubleArray(best.size) { i -> Selection.rawTechnical(best[i].photo, sig[i]) })
        fun known(v: Double) = if (v.isNaN()) 0.5 else v
        val score =
            best.indices.associate { i ->
                val p = best[i].photo
                val s = sig[i]
                var v = 0.4 * known(taste[i]) + 0.5 * known(aes[i]) + 0.3 * known(comp[i]) + 0.1 * known(sharp[i])
                val role = Roles.role(s)
                val view = s != null && (s.has("landscape") || s.has("city"))
                v +=
                    when (Roles.kind(role, s)) {
                        "scene" -> if (view) 0.3 else 0.1
                        "owner" -> 0.25
                        "people" -> 0.15
                        "animal" -> 0.0
                        "food", "detail" -> -0.7
                        "utility" -> -1.0
                        else -> -0.1
                    }
                // A portrait earns its place: whole faces, eyes open.
                if (Roles.hasFaces(s)) v += 0.6 * (Roles.people(s, eyes = true) - 0.8)
                if (Selection.soft(p, s)) v -= 2.0
                if ((p.clipped ?: 0.0) > 0.4) v -= 0.3
                // Cards are wide: an upright photo loses most of itself there.
                if (p.aspect > 0 && p.aspect < 1) v -= 0.1
                val lean = tilt[p.id]?.let(::abs)
                if (lean != null && lean >= LEAN && lean <= STEEP) v -= 0.08 + 0.02 * lean
                p.id to v
            }
        return best.map { it.photo }.sortedWith(compareByDescending<Photo> { score.getValue(it.id) }.thenBy { it.taken }.thenBy { it.id })
    }
}

/** How far a picture leans, from its long near-level lines (a horizon, a shore, a roof). */
object Horizon {
    private const val RANGE = 15.0
    private const val BINS = 61 // Half a degree each, -15..15.

    /** Degrees, positive when the right side is lower; null when no one direction stands out. */
    fun degrees(width: Int, height: Int, pixels: IntArray): Double? {
        require(width >= 3 && height >= 3 && pixels.size == width * height)
        val raw = DoubleArray(pixels.size) { i -> pixels[i].let { p -> 0.299 * ((p shr 16) and 255) + 0.587 * ((p shr 8) and 255) + 0.114 * (p and 255) } }
        // Smoothed, so a slight lean is read from the edge's slope and not from its pixel steps.
        val luma = smooth(smooth(raw, width, height), width, height)
        val bins = DoubleArray(BINS)
        var total = 0.0
        for (y in 1 until height - 1) for (x in 1 until width - 1) {
            val i = y * width + x
            val gx = luma[i - width + 1] + 2 * luma[i + 1] + luma[i + width + 1] - luma[i - width - 1] - 2 * luma[i - 1] - luma[i + width - 1]
            val gy = luma[i + width - 1] + 2 * luma[i + width] + luma[i + width + 1] - luma[i - width - 1] - 2 * luma[i - width] - luma[i - width + 1]
            val strength = hypot(gx, gy)
            if (strength < 60) continue
            // The gradient stands across the edge: a level line has it straight up or down.
            var lean = Math.toDegrees(atan2(gy, gx)) - 90
            while (lean > 90) lean -= 180
            while (lean <= -90) lean += 180
            if (abs(lean) > RANGE) continue
            bins[((lean + RANGE) * 2 + 0.5).toInt().coerceIn(0, BINS - 1)] += strength
            total += strength
        }
        // Enough of a line to run across a third of the picture.
        if (total < width / 3.0 * 120) return null
        fun around(b: Int) = (b - 2..b + 2).sumOf { bins.getOrElse(it) { 0.0 } }
        val peak = (0 until BINS).maxBy(::around)
        // Edges going every way put 8% here. Real photos, turned by known angles, read true from about 14%.
        if (around(peak) < 0.14 * total) return null
        val near = (peak - 2..peak + 2).filter { it in 0 until BINS }
        return near.sumOf { bins[it] * (it / 2.0 - RANGE) } / near.sumOf { bins[it] }
    }

    private fun smooth(v: DoubleArray, w: Int, h: Int): DoubleArray {
        val out = v.copyOf()
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            var sum = 0.0
            for (dy in -1..1) for (dx in -1..1) sum += v[(y + dy) * w + x + dx]
            out[y * w + x] = sum / 9
        }
        return out
    }
}
