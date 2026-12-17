package app.selects.mobile.faces

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.selects.mobile.gallery.MediaAccess
import app.selects.mobile.ml.InputSpec
import app.selects.mobile.ml.ModelSpec
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The face pass end to end on real camera photos, into a separate faces-bench.db (the app's own
 * faces.db is untouched). Models live in files/bench-faces: face_detect<size>.tflite, and embed/ and
 * attrib/ folders holding a QNN context model (.onnx + model.bin), or face_embed.tflite / face_attrib.tflite. Writes results.txt and, with -e sheets true, a contact
 * sheet of each person's faces (P01.jpg...) to check clustering by eye.
 */
@RunWith(AndroidJUnit4::class)
class FaceBenchmark {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val out = StringBuilder()

    private fun report(line: String) {
        Log.i("SelectsFacesBench", line)
        out.appendLine(line)
    }

    private fun spec(id: String, file: File, size: Int) =
        ModelSpec(id, id, "", "bench", if (file.extension == "onnx") "onnx" else "tflite", file.name, emptyList(), InputSpec("image", size, size, "nchw"))

    /** A model in its own folder (QNN context binaries are all called model.bin), or a .tflite beside it. */
    private fun find(dir: File, name: String): File? =
        File(dir, name).listFiles { f -> f.extension == "onnx" && !f.name.endsWith("_npu_ctx.onnx") }?.firstOrNull()
            ?: File(dir, "face_$name.tflite").takeIf { it.isFile }

    @Test
    fun facesOnCameraPhotos() {
        val dir = File(context.filesDir, "bench-faces")
        val detect = dir.listFiles { f -> f.name.startsWith("face_detect") && f.extension == "tflite" }?.firstOrNull()
        val embed = find(dir, "embed")
        val attrib = find(dir, "attrib")
        assumeTrue(detect != null && embed != null)
        val size = Regex("(\\d+)").find(detect!!.nameWithoutExtension)?.value?.toInt() ?: 1024
        val installed =
            mapOf(
                FaceModels.DETECT to (spec(FaceModels.DETECT, detect, size) to detect),
                FaceModels.EMBED to (spec(FaceModels.EMBED, embed!!, 112) to embed),
            ) + (if (attrib != null) mapOf(FaceModels.ATTRIB to (spec(FaceModels.ATTRIB, attrib, 128) to attrib)) else emptyMap())
        val count = args.getString("count")?.toInt() ?: 300
        val camera = MediaAccess.images(context).filter { it.album.equals("Camera", true) }.sortedByDescending { it.taken }
        assumeTrue(camera.isNotEmpty())
        val sample = camera.take(count)
        context.deleteDatabase("faces-bench.db")
        val t0 = System.nanoTime()
        val pipeline = FacePipeline.open(context, installed)!!
        val loadMs = (System.nanoTime() - t0) / 1e6
        report("Faces on ${android.os.Build.MODEL} (${android.os.Build.SOC_MODEL}): ${sample.size} newest camera photos; ${pipeline.describe()}; load %.0f ms".format(loadMs))
        microbenchmarks(pipeline, sample.take(12).map { it.uri })
        FaceStore(context, "faces-bench.db").use { store ->
            var decodeNs = 0L
            var inferNs = 0L
            val rows = ArrayList<PhotoFaces>()
            var sharper = 0
            sample.forEachIndexed { i, entry ->
                // As the worker reads: cached thumbnail, then a 1024 px preview only for small faces.
                var t = System.nanoTime()
                var bitmap = runCatching { FaceWorker.thumbnail(context, entry.uri.toUri()) }.getOrNull() ?: return@forEachIndexed
                var t1 = System.nanoTime()
                decodeNs += t1 - t
                var found = pipeline.detect(bitmap)
                if (pipeline.needsDetail(bitmap, found)) {
                    sharper++
                    val thumbLong = maxOf(bitmap.width, bitmap.height)
                    bitmap.recycle()
                    t = System.nanoTime()
                    bitmap = runCatching { FaceWorker.preview(context, entry.uri.toUri()) }.getOrNull() ?: return@forEachIndexed
                    val t2 = System.nanoTime()
                    decodeNs += t2 - t
                    inferNs += t - t1
                    t1 = t2
                    val k = maxOf(bitmap.width, bitmap.height).toFloat() / thumbLong
                    found = found.map { it.scaled(k) }
                }
                val faces = pipeline.faces(bitmap, found)
                inferNs += System.nanoTime() - t1
                bitmap.recycle()
                rows += PhotoFaces(i.toLong() + 1, entry.modified, faces)
            }
            store.save(rows)
            val tc = System.nanoTime()
            FaceWorker.cluster(store, refine = true)
            val clusterMs = (System.nanoTime() - tc) / 1e6
            val s = pipeline.stats
            val faces = s.faces.coerceAtLeast(1)
            val n = rows.size.coerceAtLeast(1)
            report(
                "photos=${rows.size} faces=${s.faces} sharper=$sharper decode=%.1f ms/photo (1 thread) pipeline=%.1f ms/photo detect=%.2f ms/photo embed=%.2f ms/face attrib=%.2f ms/face cluster=%.0f ms".format(
                    decodeNs / 1e6 / n, inferNs / 1e6 / n, s.detectNs / 1e6 / n, s.embedNs / 1e6 / faces, s.attribNs / 1e6 / faces, clusterMs,
                )
            )
            val people = store.people(all = true)
            report("people shown=${store.people().size} all=${people.size} sizes=${people.sortedByDescending { it.faces }.take(20).map { it.faces }}")
            val all = store.faces(rows.map { it.photoId })
            val eyes = all.values.flatten().mapNotNull { it.eyesClosed }
            report("eyes judged=${eyes.size} closed=${eyes.count { it >= Faces.CLOSED }} sunglasses=${all.values.flatten().count { (it.sunglasses ?: 0f) >= 0.5f }}")
            if (args.getString("sheets") == "true") sheets(store, rows, sample.map { it.uri }, dir)
        }
        pipeline.close()
        File(dir, "results.txt").writeText(out.toString())
    }

    /** Model-only timings (warm), input preparation, and preview decoding paths. */
    private fun microbenchmarks(pipeline: FacePipeline, uris: List<String>) {
        fun time(runs: Int, block: () -> Unit): Double {
            repeat(3) { block() }
            val t = System.nanoTime()
            repeat(runs) { block() }
            return (System.nanoTime() - t) / 1e6 / runs
        }
        val det = FloatArray(3 * pipeline.detectSize * pipeline.detectSize) { (it % 255) / 255f }
        val face112 = FloatArray(3 * 112 * 112) { (it % 255) / 255f }
        val face128 = FloatArray(3 * 128 * 128) { (it % 255) / 255f }
        report(
            "model only: detect=%.2f ms embed=%.2f ms attrib=%.2f ms".format(
                time(20) { pipeline.detect.run(det) }, time(50) { pipeline.embed.run(face112) }, time(50) { pipeline.attrib?.run(face128) },
            )
        )
        // The pipeline alternates models; switching between NPU graphs has a cost of its own.
        var td = 0L
        var te = 0L
        var ta = 0L
        repeat(3) { pipeline.detect.run(det); pipeline.embed.run(face112); pipeline.attrib?.run(face128) }
        repeat(20) {
            var t = System.nanoTime()
            pipeline.detect.run(det)
            td += System.nanoTime() - t
            t = System.nanoTime()
            pipeline.embed.run(face112)
            te += System.nanoTime() - t
            t = System.nanoTime()
            pipeline.attrib?.run(face128)
            ta += System.nanoTime() - t
        }
        report("alternating: detect=%.2f ms embed=%.2f ms attrib=%.2f ms".format(td / 20e6, te / 20e6, ta / 20e6))
        val bitmap = FaceWorker.preview(context, uris.first().toUri())
        val fake = Detection(1f, 300f, 300f, 420f, 440f, floatArrayOf(330f, 350f, 390f, 350f, 360f, 390f, 335f, 415f, 385f, 415f))
        report(
            "prep: detector input=%.1f ms aligned112=%.2f ms square128=%.2f ms (preview ${bitmap.width}x${bitmap.height} ${bitmap.config})".format(
                time(10) { FaceCrops.detectorInput(bitmap, pipeline.detectSize) }, time(30) { FaceCrops.aligned(bitmap, fake, 112) },
                time(30) { FaceCrops.square(bitmap, fake, 128) },
            )
        )
        bitmap.recycle()
        val cr = context.contentResolver
        fun decode(name: String, block: (android.net.Uri) -> android.graphics.Bitmap) {
            var size = ""
            val ms = uris.map { u ->
                val t = System.nanoTime()
                val b = block(u.toUri())
                size = "${b.width}x${b.height}"
                b.recycle()
                (System.nanoTime() - t) / 1e6
            }
            report("decode $name: %.0f ms/photo (median %.0f) last=$size".format(ms.average(), ms.sorted()[ms.size / 2]))
        }
        decode("thumb512") { cr.loadThumbnail(it, android.util.Size(512, 512), null) }
        decode("thumb1024") { cr.loadThumbnail(it, android.util.Size(1024, 1024), null) }
        decode("imagedecoder1024") { u ->
            android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(cr, u)) { d, info, _ ->
                d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                val k = 1024.0 / maxOf(info.size.width, info.size.height)
                d.setTargetSize((info.size.width * k).toInt(), (info.size.height * k).toInt())
            }
        }
        decode("preview()") { FaceWorker.preview(context, it) }
        // A face-sized region of the original (as a second pass for small faces would read).
        for (sample in listOf(1, 2)) decode("region600 sample$sample") { u ->
            cr.openInputStream(u)!!.use { stream ->
                val decoder = android.graphics.BitmapRegionDecoder.newInstance(stream)!!
                val w = decoder.width
                val h = decoder.height
                val r = android.graphics.Rect(w / 2 - 300, h / 2 - 300, w / 2 + 300, h / 2 + 300)
                decoder.decodeRegion(r, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }).also { decoder.recycle() }
            }
        }
        decode("exif orientation") { u ->
            cr.openInputStream(u)!!.use { androidx.exifinterface.media.ExifInterface(it).rotationDegrees }
            android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
        }
    }

    /** One image per shown person: up to 60 face crops, eyes-closed faces outlined red. */
    private fun sheets(store: FaceStore, rows: List<PhotoFaces>, uris: List<String>, dir: File) {
        dir.listFiles { f -> f.name.matches(Regex("P\\d+\\.jpg")) }?.forEach { it.delete() }
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val red = Paint().apply { color = android.graphics.Color.RED; style = Paint.Style.STROKE; strokeWidth = 4f }
        store.people().forEachIndexed { rank, person ->
            val faces = store.facesOf(person.id).take(60)
            val sheet = Bitmap.createBitmap(10 * 72, ((faces.size + 9) / 10) * 72, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(sheet)
            faces.forEachIndexed { k, f ->
                val bitmap = runCatching { FaceWorker.preview(context, uris[(f.photoId - 1).toInt()].toUri()) }.getOrNull() ?: return@forEachIndexed
                val src = Rect((f.x * bitmap.width).toInt(), (f.y * bitmap.height).toInt(), ((f.x + f.w) * bitmap.width).toInt(), ((f.y + f.h) * bitmap.height).toInt())
                val dst = RectF((k % 10) * 72f, (k / 10) * 72f, (k % 10) * 72f + 72, (k / 10) * 72f + 72)
                canvas.drawBitmap(bitmap, src, dst, paint)
                if ((f.eyesClosed ?: 0f) >= Faces.CLOSED) canvas.drawRect(dst, red)
                bitmap.recycle()
            }
            File(dir, "P%02d.jpg".format(rank + 1)).outputStream().use { sheet.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            sheet.recycle()
        }
    }
}
