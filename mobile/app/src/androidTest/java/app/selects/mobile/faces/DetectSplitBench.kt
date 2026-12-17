package app.selects.mobile.faces

import android.util.Log
import android.util.Size
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.selects.mobile.MediaAccess
import app.selects.mobile.SmallCopy
import app.selects.mobile.ml.Accelerator
import app.selects.mobile.ml.Engines
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * One face search split into its parts, on the main processor or the chip given with -e on GPU: preparing the picture, the model, reading its answer. On tiny-copy photos, at 512 and
 * 2048 px. Writes timings only, to files/detect-split.txt.
 */
@RunWith(AndroidJUnit4::class)
class DetectSplitBench {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val out = StringBuilder()

    private fun report(line: String) {
        Log.i("SelectsDetectSplit", line)
        out.appendLine(line)
    }

    @Test
    fun split() {
        val count = InstrumentationRegistry.getArguments().getString("count")?.toInt() ?: 20
        val tiny = ArrayList<String>()
        for (e in MediaAccess.images(context).sortedByDescending { it.taken }) {
            if (tiny.size >= count) break
            val thumb = runCatching { context.contentResolver.loadThumbnail(e.uri.toUri(), Size(512, 512), null) }.getOrNull() ?: continue
            if (SmallCopy.onlyTiny(thumb.width, thumb.height)) tiny += e.uri
            thumb.recycle()
        }
        assumeTrue(tiny.isNotEmpty())
        val (spec, file) = FaceModels.installed(context).getValue(FaceModels.DETECT)
        val size = spec.input.width.takeIf { it > 0 } ?: 1024
        val on = InstrumentationRegistry.getArguments().getString("on")?.let { Accelerator.valueOf(it) } ?: Accelerator.CPU
        val engine = Engines.open(context, spec, file, listOf(on, Accelerator.CPU))
        try {
            report("${tiny.size} tiny-copy photos; detect input $size px on ${engine.accelerator}")
            for (side in listOf(512, 2048)) {
                var prep = 0.0
                var model = 0.0
                var answer = 0.0
                var faces = 0
                // One untimed run first, so the first photo is not charged for warming up.
                SmallCopy.decode(context, tiny.first().toUri(), side).let { engine.run(FaceCrops.detectorInput(it, size).first); it.recycle() }
                for (uri in tiny) {
                    val bitmap = SmallCopy.decode(context, uri.toUri(), side)
                    var t = System.nanoTime()
                    val (input, scale) = FaceCrops.detectorInput(bitmap, size)
                    prep += (System.nanoTime() - t) / 1e6
                    t = System.nanoTime()
                    val raw = engine.run(input)
                    model += (System.nanoTime() - t) / 1e6
                    t = System.nanoTime()
                    faces += FaceGeometry.decode(raw, size / FaceGeometry.STRIDE, scale, FacePipeline.DETECT_THRESHOLD).size
                    answer += (System.nanoTime() - t) / 1e6
                    bitmap.recycle()
                }
                val n = tiny.size
                report("from $side px: prepare %.1f ms, model %.1f ms, read answer %.1f ms, total %.1f ms per search; %d faces".format(prep / n, model / n, answer / n, (prep + model + answer) / n, faces))
            }
        } finally {
            engine.close()
        }
        File(context.filesDir, "detect-split.txt").writeText(out.toString())
    }

    /** The app's own face pipeline, as the worker opens it, on the newest camera photos. */
    @Test
    fun pipeline() {
        val photos = MediaAccess.images(context).filter { it.album.equals("Camera", true) }.sortedByDescending { it.taken }.take(40)
        assumeTrue(photos.isNotEmpty())
        val pipeline = FacePipeline.open(context, FaceModels.installed(context))!!
        try {
            var faces = 0
            var t = System.nanoTime()
            for (p in photos) {
                val bitmap = FaceWorker.thumbnail(context, p.uri.toUri())
                faces += pipeline.read(bitmap).size
                bitmap.recycle()
            }
            val ms = (System.nanoTime() - t) / 1e6 / photos.size
            report("pipeline ${pipeline.describe()}: ${photos.size} photos, $faces faces, %.1f ms per photo".format(ms))
        } finally {
            pipeline.close()
        }
        File(context.filesDir, "detect-split.txt").writeText(out.toString())
    }

    /** Tiny-copy photos read as before (512, then 2048 when faces are small) and read once at 2048. */
    @Test
    fun onceAgainstTwice() {
        val count = InstrumentationRegistry.getArguments().getString("count")?.toInt() ?: 40
        val tiny = ArrayList<Pair<String, Double>>()
        for (e in MediaAccess.images(context).filter { it.album.equals("Camera", true) }.sortedByDescending { it.taken }) {
            if (tiny.size >= count) break
            val thumb = runCatching { context.contentResolver.loadThumbnail(e.uri.toUri(), Size(512, 512), null) }.getOrNull() ?: continue
            if (SmallCopy.onlyTiny(thumb.width, thumb.height)) tiny += e.uri to 0.0
            thumb.recycle()
        }
        assumeTrue(tiny.isNotEmpty())
        val pipeline = FacePipeline.open(context, FaceModels.installed(context))!!
        try {
            report("${tiny.size} tiny-copy camera photos; ${pipeline.describe()}")
            fun before(uri: String): Int {
                val small = FaceWorker.thumbnail(context, uri.toUri())
                val found = pipeline.detect(small)
                if (!pipeline.needsDetail(small, found)) return pipeline.faces(small, found).size.also { small.recycle() }
                small.recycle()
                val sharp = FaceWorker.preview(context, uri.toUri())
                return pipeline.faces(sharp, pipeline.detect(sharp)).size.also { sharp.recycle() }
            }
            fun now(uri: String): Int {
                val (bitmap, sharp) = FaceWorker.firstLook(context, uri.toUri(), 0.0)
                val found = pipeline.detect(bitmap)
                if (sharp || !pipeline.needsDetail(bitmap, found)) return pipeline.faces(bitmap, found).size.also { bitmap.recycle() }
                bitmap.recycle()
                val again = FaceWorker.preview(context, uri.toUri())
                return pipeline.faces(again, pipeline.detect(again)).size.also { again.recycle() }
            }
            before(tiny.first().first); now(tiny.first().first) // Warm up.
            for ((name, read) in listOf<Pair<String, (String) -> Int>>("before" to ::before, "now" to ::now, "before again" to ::before, "now again" to ::now)) {
                var faces = 0
                val t = System.nanoTime()
                tiny.forEach { faces += read(it.first) }
                report("%-12s %.1f ms per photo, %d faces".format(name, (System.nanoTime() - t) / 1e6 / tiny.size, faces))
            }
        } finally {
            pipeline.close()
        }
        File(context.filesDir, "detect-split.txt").writeText(out.toString())
    }

    /**
     * Screening: a face search on the tiny copy Android hands out (a few ms to load), and the full
     * read only when it shows a face. At the usual threshold and looser ones. Against reading all.
     */
    @Test
    fun screenOnTheTinyCopy() {
        val count = InstrumentationRegistry.getArguments().getString("count")?.toInt() ?: 200
        val tiny = ArrayList<String>()
        for (e in MediaAccess.images(context).filter { it.album.equals("Camera", true) }.sortedByDescending { it.taken }) {
            if (tiny.size >= count) break
            val thumb = runCatching { context.contentResolver.loadThumbnail(e.uri.toUri(), Size(512, 512), null) }.getOrNull() ?: continue
            if (SmallCopy.onlyTiny(thumb.width, thumb.height)) tiny += e.uri
            thumb.recycle()
        }
        assumeTrue(tiny.isNotEmpty())
        val pipeline = FacePipeline.open(context, FaceModels.installed(context))!!
        try {
            val (spec, file) = FaceModels.installed(context).getValue(FaceModels.DETECT)
            val size = spec.input.width.takeIf { it > 0 } ?: 1024
            val detector = Engines.open(context, spec, file, listOf(Accelerator.GPU, Accelerator.CPU))
            try {
                report("${tiny.size} tiny-copy camera photos; ${pipeline.describe()}")
                // The full read of every photo: faces per photo, and its time.
                val full = IntArray(tiny.size)
                var fullMs = 0.0
                val fullTimes = DoubleArray(tiny.size)
                var screenMs = 0.0
                val best = FloatArray(tiny.size)
                tiny.forEachIndexed { i, uri ->
                    var t = System.nanoTime()
                    val thumb = context.contentResolver.loadThumbnail(uri.toUri(), Size(512, 512), null)
                    val (input, scale) = FaceCrops.detectorInput(thumb, size)
                    val raw = detector.run(input)
                    // The strongest face the tiny copy shows, down to a very loose threshold.
                    best[i] = FaceGeometry.decode(raw, size / FaceGeometry.STRIDE, scale, 0.05f).maxOfOrNull { it.score } ?: 0f
                    thumb.recycle()
                    screenMs += (System.nanoTime() - t) / 1e6
                    t = System.nanoTime()
                    val (bitmap, _) = FaceWorker.firstLook(context, uri.toUri(), 0.0)
                    full[i] = pipeline.faces(bitmap, pipeline.detect(bitmap)).size
                    bitmap.recycle()
                    fullTimes[i] = (System.nanoTime() - t) / 1e6
                    fullMs += fullTimes[i]
                }
                val n = tiny.size
                val allFaces = full.sum()
                val withFaces = full.count { it > 0 }
                report("read all: %.0f ms per photo, %d faces in %d photos; screening alone %.0f ms per photo".format(fullMs / n, allFaces, withFaces, screenMs / n))
                for (threshold in listOf(0.55f, 0.4f, 0.3f, 0.2f, 0.1f)) {
                    val pass = best.indices.filter { best[it] >= threshold }
                    val kept = pass.sumOf { full[it] }
                    val keptPhotos = pass.count { full[it] > 0 }
                    // Screening for every photo; the full read only for those that pass.
                    val ms = screenMs / n + pass.sumOf { fullTimes[it] } / n
                    report("screen at %.2f: %d of %d photos read, %.0f ms per photo (%.1fx), %d of %d faces kept, %d of %d photos with faces".format(threshold, pass.size, n, ms, (fullMs / n) / ms, kept, allFaces, keptPhotos, withFaces))
                }
            } finally {
                detector.close()
            }
        } finally {
            pipeline.close()
        }
        File(context.filesDir, "detect-split.txt").writeText(out.toString())
    }

    /** Photos whose phone thumbnail is a real one, read as the worker reads them now and as 0.3.11 read every photo. */
    @Test
    fun realThumbnails() {
        val count = InstrumentationRegistry.getArguments().getString("count")?.toInt() ?: 100
        val real = ArrayList<String>()
        for (e in MediaAccess.images(context).sortedByDescending { it.taken }) {
            if (real.size >= count) break
            val thumb = runCatching { context.contentResolver.loadThumbnail(e.uri.toUri(), Size(512, 512), null) }.getOrNull() ?: continue
            if (!SmallCopy.onlyTiny(thumb.width, thumb.height)) real += e.uri
            thumb.recycle()
        }
        assumeTrue(real.isNotEmpty())
        val pipeline = FacePipeline.open(context, FaceModels.installed(context))!!
        try {
            var faces = 0
            var read = 0.0
            var search = 0.0
            var detectMs = 0.0
            val sizes = ArrayList<String>()
            real.take(3).forEach { FaceWorker.firstLook(context, it.toUri(), 0.0).first.let { b -> pipeline.detect(b); b.recycle() } } // Warm up.
            real.forEach { uri ->
                var t = System.nanoTime()
                val (bitmap, _) = FaceWorker.firstLook(context, uri.toUri(), 0.0)
                read += (System.nanoTime() - t) / 1e6
                t = System.nanoTime()
                val found = pipeline.detect(bitmap)
                detectMs += (System.nanoTime() - t) / 1e6
                t = System.nanoTime()
                faces += pipeline.faces(bitmap, found).size
                search += (System.nanoTime() - t) / 1e6
                sizes += "${bitmap.width}x${bitmap.height}/${bitmap.config}"
                bitmap.recycle()
            }
            val n = real.size
            report("${n} photos with a real thumbnail; ${pipeline.describe()}: read %.1f ms, detect %.1f ms, identity+eyes %.1f ms, %.1f ms per photo one at a time, %d faces".format(read / n, detectMs / n, search / n, (read + detectMs + search) / n, faces))
            report("picture sizes: " + sizes.groupingBy { it }.eachCount())
        } finally {
            pipeline.close()
        }
        File(context.filesDir, "detect-split.txt").writeText(out.toString())
    }
}
