package app.selects.mobile

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.util.Size
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qualcomm.qti.QnnDelegate
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.GpuDelegate
import app.selects.mobile.gallery.MediaAccess

/**
 * MobileCLIP2-S0 image embeddings with LiteRT: Qualcomm NPU and GPU through Qualcomm's delegate,
 * any GPU through LiteRT's own delegate, and the CPU. Models are .tflite files in files/bench.
 */
@RunWith(AndroidJUnit4::class)
class LiteRtBenchmark {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val libs = InstrumentationRegistry.getInstrumentation().context.applicationInfo.nativeLibraryDir
    private val out = StringBuilder()

    private fun report(line: String) {
        Log.i("SelectsBench", line)
        out.appendLine(line)
    }

    @Test
    fun embedCameraPhotos() {
        val dir = File(context.filesDir, "bench")
        val only = InstrumentationRegistry.getArguments().getString("models")?.split(',')
        val models =
            dir.listFiles { file -> file.extension == "tflite" && (only == null || only.any { it in file.name }) }
                ?.sortedBy { it.length() }
                .orEmpty()
        assumeTrue(models.isNotEmpty())
        androidx.work.WorkManager.getInstance(context).cancelAllWork().result.get()
        Thread.sleep(3_000)
        val camera = MediaAccess.images(context).filter { it.album.equals("Camera", true) }
        val count = InstrumentationRegistry.getArguments().getString("count")?.toInt() ?: SAMPLE
        // Spread across the whole library; read one at a time, never all in memory.
        val sample = (0 until count).map { camera[(it.toLong() * (camera.size - 1) / (count - 1)).toInt()] }
        report("LiteRT on ${android.os.Build.MODEL} (${android.os.Build.SOC_MODEL}), $count camera photos, end to end")
        val providers =
            InstrumentationRegistry.getArguments().getString("providers")?.split(',')
                ?: listOf("QNN_NPU", "QNN_GPU", "GPU", "CPU")
        var reference: FloatArray? = null
        for (model in models) {
            for (provider in providers) {
                val delegates = mutableListOf<AutoCloseable>()
                val options = Interpreter.Options().setNumThreads(4)
                try {
                    when (provider) {
                        "QNN_NPU" ->
                            QnnDelegate(
                                    QnnDelegate.Options().apply {
                                        setBackendType(QnnDelegate.Options.BackendType.HTP_BACKEND)
                                        setSkelLibraryDir(libs)
                                        setHtpPrecision(QnnDelegate.Options.HtpPrecision.HTP_PRECISION_FP16)
                                        setHtpPerformanceMode(QnnDelegate.Options.HtpPerformanceMode.HTP_PERFORMANCE_BURST)
                                        setCacheDir(context.cacheDir.path)
                                    }
                                )
                                .also {
                                    delegates.add(it)
                                    options.addDelegate(it)
                                }
                        "QNN_GPU" ->
                            QnnDelegate(
                                    QnnDelegate.Options().apply {
                                        setBackendType(QnnDelegate.Options.BackendType.GPU_BACKEND)
                                    }
                                )
                                .also {
                                    delegates.add(it)
                                    options.addDelegate(it)
                                }
                        "GPU" -> GpuDelegate().also {
                            delegates.add(it)
                            options.addDelegate(it)
                        }
                    }
                    var started = System.nanoTime()
                    val interpreter = Interpreter(model, options)
                    val loadMs = (System.nanoTime() - started) / 1e6
                    // Any model: the 4-D input is the photo, other inputs (CLIP text tokens) stay zero.
                    val imageIndex = (0 until interpreter.inputTensorCount).first { interpreter.getInputTensor(it).shape().size == 4 }
                    val shape = interpreter.getInputTensor(imageIndex).shape()
                    val channelsFirst = shape[1] == 3
                    val side = if (channelsFirst) shape[2] else shape[1]
                    val extra =
                        (0 until interpreter.inputTensorCount).associateWith {
                            ByteBuffer.allocateDirect(interpreter.getInputTensor(it).numBytes()).order(ByteOrder.nativeOrder())
                        }
                    val outputs =
                        (0 until interpreter.outputTensorCount).associateWith {
                            ByteBuffer.allocateDirect(interpreter.getOutputTensor(it).numBytes()).order(ByteOrder.nativeOrder())
                        }
                    val output = Array(1) { FloatArray(512) }
                    fun infer(image: ByteBuffer) {
                        val feed = Array<Any>(interpreter.inputTensorCount) { if (it == imageIndex) image else extra.getValue(it).rewind() }
                        outputs.values.forEach { it.rewind() }
                        interpreter.runForMultipleInputsOutputs(feed, outputs)
                        val first = outputs.getValue(0).rewind() as ByteBuffer
                        first.asFloatBuffer().get(output[0], 0, minOf(512, first.capacity() / 4))
                    }
                    val warm = sample.take(3).map {
                        val thumb = context.contentResolver.loadThumbnail(Uri.parse(it.uri), Size(384, 384), null)
                        pixels(thumb, side, channelsFirst).also { thumb.recycle() }
                    }
                    warm.forEach(::infer)
                    // The same photo should give the same vector on every processor.
                    val agreement =
                        reference?.let { ref -> cosine(ref, output[0]) }
                            ?: run {
                                reference = output[0].copyOf()
                                1.0
                            }
                    var read = 0L
                    var prepare = 0L
                    var infer = 0L
                    started = System.nanoTime()
                    for (photo in sample) {
                        var t = System.nanoTime()
                        val thumb = context.contentResolver.loadThumbnail(Uri.parse(photo.uri), Size(384, 384), null)
                        read += System.nanoTime() - t
                        t = System.nanoTime()
                        val input = pixels(thumb, side, channelsFirst)
                        thumb.recycle()
                        prepare += System.nanoTime() - t
                        t = System.nanoTime()
                        infer(input)
                        infer += System.nanoTime() - t
                    }
                    val totalS = (System.nanoTime() - started) / 1e9
                    interpreter.close()
                    report(
                        "%s %s: %d photos in %.1f s (%.1f ms/photo: read %.1f, prepare %.1f, model %.1f). Load %.0f ms, agreement %.4f"
                            .format(model.name, provider, count, totalS, totalS * 1000 / count, read / 1e6 / count, prepare / 1e6 / count, infer / 1e6 / count, loadMs, agreement)
                    )
                } catch (error: Throwable) {
                    report("${model.name} $provider: unavailable (${error.javaClass.simpleName}: ${error.message?.take(300)})")
                } finally {
                    delegates.forEach { runCatching { it.close() } }
                }
            }
        }
        File(dir, "results.txt").writeText(out.toString())
    }

    private fun cosine(a: FloatArray, b: FloatArray): Double {
        var dot = 0.0
        var x = 0.0
        var y = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            x += a[i] * a[i]
            y += b[i] * b[i]
        }
        return dot / Math.sqrt(x * y)
    }

    /** Shortest edge [side], centre crop, RGB 0..1, NHWC float32. */
    private fun pixels(source: Bitmap, side: Int = 256, channelsFirst: Boolean = false): ByteBuffer {
        val software = source.copy(Bitmap.Config.ARGB_8888, false)
        val scale = side.toFloat() / minOf(software.width, software.height)
        val scaled =
            Bitmap.createScaledBitmap(
                software,
                maxOf(side, (software.width * scale).toInt()),
                maxOf(side, (software.height * scale).toInt()),
                true,
            )
        val argb = IntArray(side * side)
        scaled.getPixels(argb, 0, side, (scaled.width - side) / 2, (scaled.height - side) / 2, side, side)
        val buffer = ByteBuffer.allocateDirect(side * side * 3 * 4).order(ByteOrder.nativeOrder())
        if (channelsFirst)
            for (shift in intArrayOf(16, 8, 0)) for (p in argb) buffer.putFloat(((p shr shift) and 255) / 255f)
        else
            for (p in argb) {
                buffer.putFloat(((p shr 16) and 255) / 255f)
                buffer.putFloat(((p shr 8) and 255) / 255f)
                buffer.putFloat((p and 255) / 255f)
            }
        buffer.rewind()
        return buffer
    }

    companion object {
        const val SAMPLE = 100
    }
}
