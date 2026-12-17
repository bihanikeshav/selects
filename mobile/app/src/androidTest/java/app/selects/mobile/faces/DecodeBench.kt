package app.selects.mobile.faces

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.Size
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.selects.mobile.MediaAccess
import app.selects.mobile.SmallCopy
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Where the time goes on photos whose phone thumbnail is the tiny copy from inside the file. Times
 * each way of reading them and the face models, on the app's installed models. Writes only timings
 * to files/decode-bench.txt; no photo leaves the phone.
 */
@RunWith(AndroidJUnit4::class)
class DecodeBench {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val out = StringBuilder()

    private fun report(line: String) {
        Log.i("SelectsDecodeBench", line)
        out.appendLine(line)
    }

    private inline fun <T> ms(block: () -> T): Pair<T, Double> {
        val t = System.nanoTime()
        val v = block()
        return v to (System.nanoTime() - t) / 1e6
    }

    @Test
    fun tinyCopyPhotos() {
        val count = InstrumentationRegistry.getArguments().getString("count")?.toInt() ?: 30
        val all = MediaAccess.images(context).sortedByDescending { it.taken }
        val tiny = ArrayList<String>()
        for (e in all) {
            if (tiny.size >= count) break
            val thumb = runCatching { context.contentResolver.loadThumbnail(e.uri.toUri(), Size(512, 512), null) }.getOrNull() ?: continue
            if (SmallCopy.onlyTiny(thumb.width, thumb.height)) tiny += e.uri
            thumb.recycle()
        }
        assumeTrue(tiny.isNotEmpty())
        val pipeline = FacePipeline.open(context, FaceModels.installed(context))!!
        try {
            report("${tiny.size} tiny-copy photos on ${android.os.Build.MODEL}; ${pipeline.describe()}")
            val sums = LinkedHashMap<String, Double>()
            val counts = HashMap<String, Int>()
            fun add(k: String, v: Double) { sums[k] = (sums[k] ?: 0.0) + v; counts[k] = (counts[k] ?: 0) + 1 }
            var detail = 0
            val mimes = HashMap<String, Int>()
            for (uri in tiny) {
                val u = uri.toUri()
                val mime = context.contentResolver.getType(u) ?: "?"
                mimes[mime] = (mimes[mime] ?: 0) + 1
                val (thumb, tThumb) = ms { context.contentResolver.loadThumbnail(u, Size(512, 512), null) }
                add("thumbnail 512 (tiny)", tThumb); thumb.recycle()
                val (b512, t512) = ms { SmallCopy.decode(context, u, 512) }
                add("decode 512", t512)
                val (found512, tDet512) = ms { pipeline.detect(b512) }
                add("detect on 512", tDet512)
                val needs = pipeline.needsDetail(b512, found512)
                if (needs) detail++
                b512.recycle()
                val (b1024, t1024) = ms { SmallCopy.decode(context, u, 1024) }
                add("decode 1024", t1024); b1024.recycle()
                val (b2048, t2048) = ms { SmallCopy.decode(context, u, 2048) }
                add("decode 2048", t2048)
                val (found, tDet) = ms { pipeline.detect(b2048) }
                add("detect on 2048", tDet)
                val (_, tFaces) = ms { pipeline.faces(b2048, found) }
                add("embed+attrib on 2048", tFaces)
                val (small, tScale) = ms { Bitmap.createScaledBitmap(b2048, b2048.width / 4, b2048.height / 4, true) }
                add("scale 2048 to 512", tScale); small.recycle(); b2048.recycle()
                if (mime == "image/jpeg") {
                    val (s2, tS2) = ms { context.contentResolver.openInputStream(u)!!.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 2 }) } }
                    add("jpeg sample/2 (jpeg only)", tS2); s2?.recycle()
                }
            }
            report("types: $mimes; ${detail} of ${tiny.size} needed the sharper pass")
            sums.forEach { (k, v) -> report("%-28s %7.1f ms per photo (%d)".format(k, v / counts.getValue(k), counts.getValue(k))) }
            File(context.filesDir, "decode-bench.txt").writeText(out.toString())
        } finally {
            pipeline.close()
        }
    }
}
