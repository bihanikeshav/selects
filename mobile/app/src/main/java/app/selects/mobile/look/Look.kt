package app.selects.mobile.look

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * What can be measured in one photo, without any model. [focus] and [face] are 0 blurred to 1 sharp;
 * [motion] is 0..1 (edges steep one way only: shake or movement); [under] and [over] are stops.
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
        const val VERSION = 2
        const val SHARP = 0.70f
        private const val SHARP_SHAKEN = 0.95f
        const val MOVED = 0.45f
        const val SHAKEN = 0.60f
        /** A face smaller than this share of the picture says nothing about its focus. */
        const val FACE_AREA = 0.004f
    }
}

/** One face to measure: its box as shares of the picture. */
class FaceBoxOf(val x: Float, val y: Float, val w: Float, val h: Float)

/** Measures a photo from a preview about 2048 px long: focus and shake with [Focus], and the light. */
object Looks {
    /** The preview to measure: faces need more than the 1024 px the whole picture is judged at. */
    const val PREVIEW = 2048
    /** Faces are measured this wide, so a near and a far face read alike. Never enlarged. */
    private const val FACE_WIDE = 100
    /** Narrower than this in the preview, a face is not measured. */
    private const val FACE_LEAST = 36
    private const val FACES = 6
    private const val SKIN_AREA = 0.003f

    fun of(photo: Gray, faces: List<FaceBoxOf>): Look {
        val whole = photo.fit(Focus.LONG)
        val frame = Focus.frame(whole)
        // Largest first: the first is who the photo is of.
        val largest = faces.sortedByDescending { it.w * it.h }.take(FACES)
        val focus = largest.map { face(photo, it) }
        val main = largest.firstOrNull()
        val (under, over) = light(whole, main?.takeIf { it.w * it.h >= SKIN_AREA }?.let { skin(photo, it) })
        return Look(
            frame.score ?: Focus.UNKNOWN, frame.motion, under, over,
            face = focus.firstOrNull(),
            faceArea = main?.let { it.w * it.h } ?: 0f,
            others = focus.drop(1).filterNotNull().maxOrNull(),
        )
    }

    private fun part(photo: Gray, f: FaceBoxOf, l: Float, t: Float, r: Float, b: Float) =
        photo.crop(
            ((f.x + f.w * l) * photo.w).toInt(), ((f.y + f.h * t) * photo.h).toInt(),
            ((f.x + f.w * r) * photo.w).toInt() + 1, ((f.y + f.h * b) * photo.h).toInt() + 1,
        )

    private fun face(photo: Gray, f: FaceBoxOf): Float? {
        val wide = f.w * photo.w
        if (wide < FACE_LEAST) return null
        val g = part(photo, f, 0f, 0f, 1f, 1f)
        return Focus.face(g.fit((max(g.w, g.h) * min(1f, FACE_WIDE / wide)).roundToInt().coerceAtLeast(8)))
    }

    private fun skin(photo: Gray, f: FaceBoxOf): Gray? = part(photo, f, 0.2f, 0.25f, 0.8f, 0.85f).takeIf { it.px.size >= 16 }

    // ---- Light, in stops -----------------------------------------------------------------------

    /** Brightness as light, 0..1: twice the value is one stop. */
    private fun linear(v: Float) = (v.coerceAtLeast(0f) / 255.0).pow(2.2)

    private fun stops(a: Double, b: Double) = ln(a / b) / ln(2.0)

    /** The brightness below which a share [q] of the pixels lie, and the share that is white. */
    private class Tones(g: Gray) {
        private val counts = IntArray(256).also { c -> for (v in g.px) c[(v + 0.5f).toInt().coerceIn(0, 255)]++ }
        private val size = g.px.size

        fun at(q: Double): Double {
            var left = q * size
            for (v in 0..255) {
                left -= counts[v]
                if (left <= 0) return max(0.002, linear(v.toFloat()))
            }
            return 1.0
        }

        val white = (250..255).sumOf { counts[it] } / size.toDouble()
    }

    /**
     * Stops too dark and too bright. A photo is too dark by as much as it could be brightened before
     * its highlights are lost, if its middle is dark too. It is too bright when its middle is, or when
     * much of it is white. With a face, its [skin] decides: a lit face in a dark room is fine.
     */
    fun light(g: Gray, skin: Gray? = null): Pair<Float, Float> {
        if (g.px.isEmpty()) return 0f to 0f
        val all = Tones(g)
        var under = max(0.0, min(stops(0.75, all.at(0.99)), stops(0.18, all.at(0.5))))
        var over = max(0.0, stops(all.at(0.5), 0.40)) + 4 * max(0.0, all.white - 0.15)
        if (skin != null) {
            val face = Tones(skin)
            val dark = max(0.0, stops(0.06, face.at(0.6)))
            val bright = max(0.0, stops(face.at(0.6), 0.62)) + 4 * max(0.0, face.white - 0.10)
            // The rest of the picture may add a stop, not more.
            under = max(dark, min(under, dark + 1))
            over = max(bright, min(over, bright + 1))
        }
        return under.toFloat() to over.toFloat()
    }
}

/** This picture no longer than [long]. Every old pixel is shared out over the new ones it falls on. */
fun Gray.fit(long: Int): Gray {
    if (max(w, h) <= long || w == 0 || h == 0) return this
    val small = long / max(w, h).toDouble()
    val (nw, nh) = (w * small).roundToInt().coerceAtLeast(1) to (h * small).roundToInt().coerceAtLeast(1)
    val narrow = shrink(px, w, h, nw, across = true)
    return Gray(nw, nh, shrink(narrow, nw, h, nh, across = false))
}

/** [from], [w] by [h], made [to] pixels long in one direction. */
private fun shrink(from: FloatArray, w: Int, h: Int, to: Int, across: Boolean): FloatArray {
    val length = if (across) w else h
    val lines = if (across) h else w
    val out = FloatArray(to * lines)
    val scale = to / length.toDouble()
    for (i in 0 until length) {
        val start = i * scale
        val first = start.toInt().coerceAtMost(to - 1)
        // Less than one new pixel wide, an old one falls on two at most.
        val here = min(scale, first + 1 - start).toFloat()
        val next = (scale - here).toFloat()
        for (line in 0 until lines) {
            val v = if (across) from[line * w + i] else from[i * w + line]
            out[if (across) line * to + first else first * w + line] += v * here
            if (next > 1e-6f && first + 1 < to) out[if (across) line * to + first + 1 else (first + 1) * w + line] += v * next
        }
    }
    return out
}
