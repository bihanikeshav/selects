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
        engine.close()
        File(context.filesDir, "detect-split.txt").writeText(out.toString())
    }

    /** The app's own face pipeline, as the worker opens it, on the newest camera photos. */
    @Test
    fun pipeline() {
        val photos = MediaAccess.images(context).filter { it.album.equals("Camera", true) }.sortedByDescending { it.taken }.take(40)
        assumeTrue(photos.isNotEmpty())
        val pipeline = FacePipeline.open(context, FaceModels.installed(context))!!
        var faces = 0
        var t = System.nanoTime()
        for (p in photos) {
            val bitmap = FaceWorker.thumbnail(context, p.uri.toUri())
            faces += pipeline.read(bitmap).size
            bitmap.recycle()
        }
        val ms = (System.nanoTime() - t) / 1e6 / photos.size
        report("pipeline ${pipeline.describe()}: ${photos.size} photos, $faces faces, %.1f ms per photo".format(ms))
        pipeline.close()
        File(context.filesDir, "detect-split.txt").writeText(out.toString())
    }
}
