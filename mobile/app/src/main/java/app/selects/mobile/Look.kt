package app.selects.mobile

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * What can be measured in one photo, without any model. [focus] and [face] are 0 blurred to 1 sharp;
 * [motion] is 0..1 (edges wide one way only: shake or movement); [under] and [over] are stops.
 * [face] is the focus of the main face, null when no face is big enough to say. [faceArea] is its
 * share of the picture. [others] is the sharpest other face.
 */
data class Look(
    val focus: Float,
    val motion: Float,
    val under: Float,
    val over: Float,
    val face: Float? = null,
    val faceArea: Float = 0f,
    val others: Float? = null,
) {
    /** Focus of the main face, when it is large enough to matter. */
    val mainFace: Float?
        get() = face?.takeIf { faceArea >= FACE_AREA }

    /** The part that matters is sharp, whatever the rest of the picture does. */
    val subjectSharp: Boolean
        get() = mainFace?.let { it >= (if (motion >= SHAKEN) SHARP_SHAKEN else SHARP) } ?: (focus >= SHARP && motion < MOVED)

    companion object {
        /** Bump to measure every photo again. */
        const val VERSION = 1
        const val SHARP = 0.75f
        private const val SHARP_SHAKEN = 0.9f
        const val MOVED = 0.40f
        const val SHAKEN = 0.65f
        /** A face smaller than this share of the picture says nothing about its focus. */
        const val FACE_AREA = 0.005f
    }
}

/** One face to measure: its box as shares of the picture. */
class FaceBoxOf(val x: Float, val y: Float, val w: Float, val h: Float)

/**
 * Measures a photo from a preview about 2048 px long. The exposure method and the way a face is
 * measured come from Pelli Instant (MIT License, Copyright (c) 2026 Synapsr), like [Focus].
 */
object Looks {
    /** The preview to measure: faces need more than the 1024 px the whole picture is judged at. */
    const val PREVIEW = 2048
    /** Faces are measured this wide, so a near and a far face read alike. Never enlarged. */
    private const val FACE_WIDE = 150
    /** Narrower than this in the preview, a face is not measured. */
    private const val FACE_LEAST = 36
    private const val EDGES_LEAST = 12
    /** Below this the eyes alone do not decide. */
    private const val EYES_SOFT = 0.75f

    fun of(photo: Gray, faces: List<FaceBoxOf>): Look {
        val whole = photo.fit(Focus.LONG)
        val frame = Focus.frame(whole)
        val light = light(whole)
        // Largest first: the first is who the photo is of.
        val measured = faces.sortedByDescending { it.w * it.h }.take(6).map { it to face(photo, it) }
        val main = measured.firstOrNull()
        val skin = main?.takeIf { it.first.w * it.first.h >= SKIN_AREA }?.let { skin(photo, it.first) }
        val (under, over) = if (skin == null) light else withSkin(light, skin)
        return Look(
            frame.score, frame.motion, under, over,
            face = main?.second,
            faceArea = main?.first?.let { it.w * it.h } ?: 0f,
            others = measured.drop(1).mapNotNull { it.second }.maxOrNull(),
        )
    }

    /** Focus of a face, from the eyes and brows; from the whole face when they show too little. */
    private fun face(photo: Gray, f: FaceBoxOf): Float? {
        val wide = f.w * photo.w
        if (wide < FACE_LEAST) return null
        fun part(l: Float, t: Float, r: Float, b: Float): Gray =
            photo.crop(
                floor((f.x + f.w * l) * photo.w).toInt(), floor((f.y + f.h * t) * photo.h).toInt(),
                floor((f.x + f.w * r) * photo.w).toInt() + 1, floor((f.y + f.h * b) * photo.h).toInt() + 1,
            ).let { it.fit((max(it.w, it.h) * min(1f, FACE_WIDE / wide)).roundToInt().coerceAtLeast(8)) }
        val around = part(-.05f, .05f, 1.05f, .95f)
        val noise = Focus.noise(around)
        val eyes = Focus.region(part(.08f, .22f, .92f, .58f), noise)
        if (eyes.edges >= EDGES_LEAST) {
            if (eyes.score >= EYES_SOFT) return eyes.score
            // Narrowed or shaded eyes have few hard edges. Out of focus, the nose and mouth are soft too.
            val rest = Focus.region(part(.12f, .22f, .88f, .90f), noise)
            return if (rest.edges >= EDGES_LEAST) max(eyes.score, rest.score) else eyes.score
        }
        return Focus.region(around, noise).takeIf { it.edges >= EDGES_LEAST }?.score
    }

    // ---- Exposure, in stops --------------------------------------------------------------------

    private const val SKIN_AREA = 0.003f

    private fun linear(v: Double) = if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4)

    private fun stops(a: Double, b: Double) = ln(max(1e-6, linear(a)) / max(1e-6, linear(b))) / ln(2.0)

    /** Stops too dark (from the highlights) and too bright (from the middle and what is blown out). */
    fun light(g: Gray): Pair<Float, Float> {
        if (g.px.isEmpty()) return 0f to 0f
        val hist = IntArray(256)
        for (v in g.px) hist[(v + .5f).toInt().coerceIn(0, 255)]++
        val n = g.px.size.toDouble()
        fun at(q: Double): Double {
            val target = max(.5, q * n)
            var sum = 0.0
            for (k in 0..255) {
                if (hist[k] > 0 && sum + hist[k] >= target) return ((k - .5 + (target - sum) / hist[k]) / 255).coerceIn(0.0, 1.0)
                sum += hist[k]
            }
            return 1.0
        }
        val median = at(.5)
        val top = at(.999)
        val blown = (250..255).sumOf { hist[it] } / n
        val high = stops(.80, max(.02, at(.98))).coerceIn(0.0, 8.0)
        val highest = stops(.80, max(.02, top)).coerceIn(0.0, 8.0)
        // Bright points that are not blown out: exposed for them on purpose, as in a night scene.
        val kept = ((.995 - top) / .03).coerceIn(0.0, 1.0)
        val anchor = high + kept * (min(highest + .5, high) - high)
        val low = .10 + .20 * (highest - .5).coerceIn(0.0, 1.0)
        val middle = .30 + kept * (low - .30)
        val dark = stops(.40, max(.01, median)).coerceIn(0.0, 10.0)
        val under = anchor + middle * (dark - anchor).coerceAtLeast(0.0)
        val over = (stops(median, .50) - .50).coerceAtLeast(0.0) + 2.5 * (blown - .12).coerceAtLeast(0.0)
        return under.toFloat() to over.toFloat()
    }

    /** Brightness of the face's skin (0..1) and how much of it is blown out. */
    private fun skin(photo: Gray, f: FaceBoxOf): Pair<Double, Double>? {
        val g = photo.crop(((f.x + f.w * .2f) * photo.w).toInt(), ((f.y + f.h * .25f) * photo.h).toInt(), ((f.x + f.w * .8f) * photo.w).toInt(), ((f.y + f.h * .85f) * photo.h).toInt()).fit(96)
        if (g.px.size < 16) return null
        val sorted = g.px.sortedArray()
        return sorted[((sorted.size - 1) * .65f).roundToInt()] / 255.0 to sorted.count { it >= 250 } / sorted.size.toDouble()
    }

    /** With a face, its skin decides: a lit face in a dark room, or before a white sky, is fine. */
    private fun withSkin(light: Pair<Float, Float>, skin: Pair<Double, Double>): Pair<Float, Float> {
        val under = stops(.30, max(.005, skin.first)).coerceAtLeast(0.0)
        val over = stops(skin.first, .80).coerceAtLeast(0.0) + 3 * (skin.second - .10).coerceAtLeast(0.0)
        return max(under, min(light.first.toDouble(), under + 1.5)).toFloat() to max(over, min(light.second.toDouble(), over + 1.0)).toFloat()
    }
}

/** This picture no longer than [long], each new pixel the mean of the ones it covers. */
fun Gray.fit(long: Int): Gray {
    if (max(w, h) <= long || w == 0 || h == 0) return this
    val k = long / max(w, h).toDouble()
    val dw = (w * k).roundToInt().coerceAtLeast(1)
    val dh = (h * k).roundToInt().coerceAtLeast(1)
    val across = shares(w, dw)
    val down = shares(h, dh)
    val mid = FloatArray(dw * h)
    for (y in 0 until h) for (x in 0 until dw) {
        var v = 0f
        val s = across[x]
        for (j in s.second.indices) v += s.second[j] * px[y * w + s.first + j]
        mid[y * dw + x] = v
    }
    val out = FloatArray(dw * dh)
    for (y in 0 until dh) {
        val s = down[y]
        for (j in s.second.indices) {
            val f = s.second[j]
            val from = (s.first + j) * dw
            for (x in 0 until dw) out[y * dw + x] += f * mid[from + x]
        }
    }
    return Gray(dw, dh, out)
}

/** For each new pixel along one side: the first old one it covers, and the weight of each. */
private fun shares(from: Int, to: Int): Array<Pair<Int, FloatArray>> =
    Array(to) { i ->
        val k = from / to.toDouble()
        val a = i * k
        val b = min(from.toDouble(), a + k)
        val first = a.toInt()
        val last = min(from - 1, if (abs(b - floor(b)) < 1e-9) b.toInt() - 1 else b.toInt())
        first to FloatArray(last - first + 1) { j -> ((min(b, first + j + 1.0) - max(a, (first + j).toDouble())) / (b - a)).toFloat() }
    }
