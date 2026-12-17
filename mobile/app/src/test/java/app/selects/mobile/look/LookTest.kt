package app.selects.mobile.look

import java.io.File
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import app.selects.mobile.db.Photo
import app.selects.mobile.cull.Culling
import app.selects.mobile.cull.FaceSig
import app.selects.mobile.cull.PhotoSignals
import app.selects.mobile.cull.Strictness

class LookTest {
    /** Soft-cornered blocks of many greys: edges in every direction, like a town or a wood. */
    private fun scene(w: Int = 1024, h: Int = 768, contrast: Float = 1f, seed: Int = 7): Gray {
        val r = java.util.Random(seed.toLong())
        val px = FloatArray(w * h) { 120f }
        repeat(900) {
            val cx = r.nextInt(w)
            val cy = r.nextInt(h)
            val size = 8 + r.nextInt(40)
            val v = 128 + (r.nextInt(200) - 100) * contrast
            val turn = r.nextInt(3)
            for (y in (cy - size).coerceAtLeast(0) until (cy + size).coerceAtMost(h)) for (x in (cx - size).coerceAtLeast(0) until (cx + size).coerceAtMost(w)) {
                val dx = abs(x - cx)
                val dy = abs(y - cy)
                if (turn == 0 || (turn == 1 && dx + dy < size) || (turn == 2 && dx * dx + dy * dy < size * size)) px[y * w + x] = v
            }
        }
        return blurred(Gray(w, h, px), .5, .5)
    }

    private fun blurred(g: Gray, sx: Double, sy: Double): Gray {
        fun pass(p: FloatArray, s: Double, step: Int, along: Int): FloatArray {
            if (s <= 0) return p
            val n = (s * 3).toInt() + 1
            val k = DoubleArray(2 * n + 1) { exp(-((it - n) / s).pow(2) / 2) }
            val sum = k.sum()
            return FloatArray(p.size) { i ->
                val at = if (step == 1) i % g.w else i / g.w
                var v = 0.0
                for (j in k.indices) v += k[j] * p[i + ((at + j - n).coerceIn(0, along - 1) - at) * step]
                (v / sum).toFloat()
            }
        }
        return Gray(g.w, g.h, pass(pass(g.px, sx, 1, g.w), sy, g.w, g.h))
    }

    /** [inside] in the box, [outside] around it. */
    private fun joined(inside: Gray, outside: Gray, f: FaceBoxOf): Gray {
        val px = outside.px.copyOf()
        for (y in (f.y * inside.h).toInt() until ((f.y + f.h) * inside.h).toInt()) for (x in (f.x * inside.w).toInt() until ((f.x + f.w) * inside.w).toInt()) px[y * inside.w + x] = inside.px[y * inside.w + x]
        return Gray(inside.w, inside.h, px)
    }

    private val face = FaceBoxOf(.4f, .3f, .2f, .3f)

    @Test
    fun focusFallsWithBlurAndNotWithContrast() {
        val sharp = scene()
        val scores = listOf(0.0, 1.0, 1.5, 2.5).map { Looks.of(blurred(sharp, it, it), emptyList()).focus }
        assertTrue("$scores", scores[0] > .85f && scores[3] < .2f && scores.zipWithNext().all { (a, b) -> a > b })
        assertTrue("low contrast is not blur", Looks.of(scene(contrast = .25f), emptyList()).focus > .8f)
        assertEquals("nothing to measure", Focus.UNKNOWN, Looks.of(Gray(1024, 768, FloatArray(1024 * 768) { 90f }), emptyList()).focus, .001f)
    }

    @Test
    fun shakeIsToldFromAMissedFocus() {
        val sharp = scene()
        val shaken = Looks.of(blurred(sharp, 3.0, 0.0), emptyList())
        val missed = Looks.of(blurred(sharp, 2.5, 2.5), emptyList())
        assertTrue("$shaken", shaken.motion >= Look.SHAKEN)
        assertTrue("$missed", missed.motion < .2f)
        assertTrue(Looks.of(sharp, emptyList()).motion < .2f)
    }

    @Test
    fun theFaceDecides() {
        val sharp = scene()
        val soft = blurred(sharp, 4.0, 4.0)
        val portrait = Looks.of(joined(sharp, soft, face), listOf(face))
        assertTrue("$portrait", portrait.face!! > .75f && portrait.subjectSharp)
        val missed = Looks.of(joined(soft, sharp, face), listOf(face))
        assertTrue("$missed", missed.focus > .8f && missed.face!! < .3f)
        assertFalse(missed.subjectSharp)
        assertNull("too small to say", Looks.of(sharp, listOf(FaceBoxOf(.5f, .5f, .01f, .01f))).face)
    }

    @Test
    fun anEdgeBesideAFaceDoesNotMakeItSharp() {
        val g = Gray(200, 200, FloatArray(200 * 200) { if (it / 200 < 142) 80f else 180f })
        assertEquals(0f, Looks.of(g, listOf(FaceBoxOf(.25f, .25f, .495f, .495f))).face!!, .001f)
    }

    @Test
    fun aStillCornerMeansNoShake() {
        val sharp = scene()
        val moved = blurred(sharp, 3.0, 0.0)
        assertTrue(Looks.of(joined(sharp, moved, FaceBoxOf(0f, 0f, .4f, .4f)), emptyList()).motion < Look.MOVED)
    }

    @Test
    fun stopsAreReadFromTheLight() {
        fun exposed(stops: Double) = scene().let { g -> Gray(g.w, g.h, FloatArray(g.px.size) { i -> (((g.px[i] / 255.0).pow(2.2) * 2.0.pow(stops)).coerceAtMost(1.0).pow(1 / 2.2) * 255).toFloat() }) }
        val normal = Looks.light(exposed(0.0))
        assertTrue("$normal", normal.first < .7f && normal.second < .5f)
        assertTrue(Looks.light(exposed(-3.0)).first > 2.2f)
        assertTrue(Looks.light(exposed(3.0)).second > 1.8f)
        // A lit face in a dark room.
        val dark = exposed(-4.0)
        assertTrue(Looks.of(joined(exposed(0.0), dark, face), listOf(face)).under < Looks.of(dark, listOf(face)).under)
    }

    /** Measures previews written by scripts/looks_eval.py: SELECTS_LOOKS names their folder. */
    @Test
    fun report() {
        val dir = System.getenv("SELECTS_LOOKS")?.let(::File)
        assumeTrue(dir?.isDirectory == true)
        val lines = File(dir, "list.tsv").readLines().map { it.split('\t') }
        val start = System.nanoTime()
        File(dir, "looks.tsv").writeText(
            java.util.concurrent.ForkJoinPool(2).submit<List<String>> { lines.parallelStream().map { (name, w, h, boxes) ->
                val bytes = File(dir, "$name.gray").readBytes()
                val g = Gray(w.toInt(), h.toInt(), FloatArray(bytes.size) { (bytes[it].toInt() and 255).toFloat() })
                val faces = boxes.split(';').filter { it.isNotBlank() }.map { b -> b.split(',').map { it.toFloat() }.let { FaceBoxOf(it[0], it[1], it[2], it[3]) } }
                val l = Looks.of(g, faces)
                listOf(name, l.focus, l.motion, l.under, l.over, l.face, l.faceArea, l.others, l.subjectSharp).joinToString("\t")
            }.toList() }.get().joinToString("\n")
        )
        println("looks: ${lines.size} in ${(System.nanoTime() - start) / 1_000_000} ms")
    }

    /** Which photos are called faulty by today's rules and by the measurements: set SELECTS_LOOKS. */
    @Test
    fun rejects() {
        val dir = java.io.File(System.getenv("SELECTS_LOOKS") ?: return)
        assumeTrue(java.io.File(dir, "today.tsv").exists())
        val today = java.io.File(dir, "today.tsv").readLines().associate { l -> l.split('\t').let { it[0] to it } }
        val boxes = java.io.File(dir, "list.tsv").readLines().associate { l -> l.split('\t').let { it[0] to it.getOrElse(3) { "" }.split(';').filter(String::isNotBlank).map { b -> b.split(',').map(String::toFloat) } } }
        val out = StringBuilder()
        java.io.File(dir, "looks.tsv").readLines().map { it.split('\t') }.filter { '~' !in it[0] }.forEach { r ->
            val t = today.getValue(r[0])
            val look = Look(r[1].toFloat(), r[2].toFloat(), r[3].toFloat(), r[4].toFloat(), r[5].toFloatOrNull(), r[6].toFloatOrNull() ?: 0f, r[7].toFloatOrNull())
            val p = Photo(1, "u", r[0], "ready", null, 70, null, "unreviewed", null, taken = 1, bytes = 1, source = "gallery", detail = t[2].toDouble(), clipped = t.getOrNull(3)?.toDoubleOrNull() ?: 0.0)
            val old = PhotoSignals(quality = t[1].toFloat(), faceList = boxes[r[0]].orEmpty().map { b -> FaceSig(null, false, b[0], b[1], b[2], b[3], null, 200) })
            fun say(s: PhotoSignals) = Culling.failure(p, s, Strictness.BALANCED, true)?.let { "${it.reason}${if (it.severe) "!" else ""}" } ?: "-"
            out.append(r[0]).append('\t').append(say(old)).append('\t').append(say(old.copy(look = look, subjectSharp = look.subjectSharp))).append('\n')
        }
        java.io.File(dir, "rejects.tsv").writeText(out.toString())
    }
}
