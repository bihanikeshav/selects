package app.selects.mobile

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.util.Size
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.FloatBuffer
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import app.selects.mobile.gallery.MediaAccess
import app.selects.mobile.media.PhotoAnalysis

/**
 * How long would it take to embed every photo with a small CLIP model on this phone?
 *
 * Push models first (see scripts/embedding_benchmark.sh). Results go to logcat (tag SelectsBench)
 * and files/bench/results.txt. Not part of the app; needs no app code changes.
 */
@RunWith(AndroidJUnit4::class)
class EmbeddingBenchmark {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val out = StringBuilder()

    private fun report(line: String) {
        Log.i("SelectsBench", line)
        out.appendLine(line)
    }

    @Test
    fun embedCameraPhotos() {
        val dir = File(context.filesDir, "bench")
        val args = InstrumentationRegistry.getArguments()
        val only = args.getString("models")?.split(',')
        val providers = args.getString("providers")?.split(',') ?: listOf("CPU", "XNNPACK", "NNAPI", "NNAPI_FP16")
        val models =
            dir.listFiles { file -> file.extension == "onnx" && (only == null || only.any { it in file.name }) }
                ?.sortedBy { it.length() }
                .orEmpty()
        assumeTrue(models.isNotEmpty())
        // The app's own background analysis would compete for the same cores.
        androidx.work.WorkManager.getInstance(context).cancelAllWork().result.get()
        Thread.sleep(3_000)
        val camera = MediaAccess.images(context).filter { it.album.equals("Camera", true) }
        // Evenly spread across the library: old and new photos, different cameras and sizes.
        val sample = (0 until SAMPLE).map { camera[it * (camera.size - 1) / (SAMPLE - 1)] }
        report("Device: ${android.os.Build.MODEL}, ${Runtime.getRuntime().availableProcessors()} cores")
        report("Library: %,d camera photos, %,d on the phone. Sample: $SAMPLE".format(camera.size, MediaAccess.images(context).size))

        // 1. Thumbnails, as the app reads them now.
        var started = System.nanoTime()
        val thumbnails =
            sample.map { context.contentResolver.loadThumbnail(Uri.parse(it.uri), Size(384, 384), null) }
        val thumbMs = (System.nanoTime() - started) / 1e6 / SAMPLE
        report("Thumbnail read (384px, one thread): %.1f ms/photo".format(thumbMs))

        // 2. The analysis the app already runs (detail, exposure, visual fingerprint).
        started = System.nanoTime()
        thumbnails.forEach { PhotoAnalysis.analyze(it) }
        report("Current analysis (detail + fingerprint): %.1f ms/photo".format((System.nanoTime() - started) / 1e6 / SAMPLE))

        // 2b. The same analysis the way the app runs it: several photos at once, end to end.
        val pipeline = (0 until PIPELINE).map { camera[(it * 7919L % camera.size).toInt()] }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(6)
        started = System.nanoTime()
        pipeline
            .map { photo ->
                pool.submit {
                    val bitmap = context.contentResolver.loadThumbnail(Uri.parse(photo.uri), Size(640, 640), null)
                    PhotoAnalysis.analyze(bitmap)
                    bitmap.recycle()
                }
            }
            .forEach { it.get() }
        pool.shutdown()
        val pipelineMs = (System.nanoTime() - started) / 1e6 / PIPELINE
        report(
            "Cleanup analysis, 6 at a time, %d photos: %.1f ms/photo. All 35,154 photos: %.1f min"
                .format(PIPELINE, pipelineMs, pipelineMs * 35_154 / 60_000)
        )

        // 3. CLIP preprocessing: shortest edge 256, centre crop, RGB scaled to 0..1, CHW.
        started = System.nanoTime()
        val inputs = thumbnails.map { pixels(it) }
        report("Resize + crop + tensor: %.1f ms/photo".format((System.nanoTime() - started) / 1e6 / SAMPLE))

        val env = OrtEnvironment.getEnvironment()
        for (model in models) {
            for (provider in providers) {
                val options =
                    OrtSession.SessionOptions().apply {
                        setIntraOpNumThreads(4)
                        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                        // "QNNX:key=value+key=value": the HTP backend with explicit options, NPU only.
                        if (provider.startsWith("QNNX")) {
                            addConfigEntry("session.disable_cpu_ep_fallback", "1")
                            setSessionLogLevel(ai.onnxruntime.OrtLoggingLevel.ORT_LOGGING_LEVEL_VERBOSE)
                            val libs = InstrumentationRegistry.getInstrumentation().context.applicationInfo.nativeLibraryDir
                            android.system.Os.setenv("ADSP_LIBRARY_PATH", "$libs;/vendor/lib/rfsa/adsp;/vendor/dsp/cdsp;/system/lib/rfsa/adsp;/dsp", true)
                            val extra =
                                provider.substringAfter(':', "").split('+').filter { '=' in it }.associate {
                                    it.substringBefore('=') to it.substringAfter('=')
                                }
                            addQnn(mapOf("backend_path" to "libQnnHtp.so") + extra)
                        }
                        when (provider) {
                            "XNNPACK" -> addXnnpack(mapOf("intra_op_num_threads" to "4"))
                            "NNAPI" -> addNnapi()
                            // Qualcomm's own runtime on the Adreno GPU.
                            "QNN_GPU" -> addQnn(mapOf("backend_path" to "libQnnGpu.so"))
                            // Qualcomm's own runtime on the Hexagon NPU, in half precision.
                            // Fail loudly instead of silently running on the CPU.
                            "QNN_HTP_ONLY" -> {
                                addConfigEntry("session.disable_cpu_ep_fallback", "1")
                                val libs = InstrumentationRegistry.getInstrumentation().context.applicationInfo.nativeLibraryDir
                                android.system.Os.setenv("ADSP_LIBRARY_PATH", "$libs;/vendor/lib/rfsa/adsp;/vendor/dsp/cdsp;/system/lib/rfsa/adsp;/dsp", true)
                                addQnn(mapOf("backend_path" to "libQnnHtp.so", "enable_htp_fp16_precision" to "1", "htp_performance_mode" to "burst"))
                            }
                            "QNN_HTP" -> {
                                val libs = InstrumentationRegistry.getInstrumentation().context.applicationInfo.nativeLibraryDir
                                android.system.Os.setenv(
                                    "ADSP_LIBRARY_PATH",
                                    "$libs;/vendor/lib/rfsa/adsp;/vendor/dsp/cdsp;/system/lib/rfsa/adsp;/dsp",
                                    true,
                                )
                                addQnn(
                                    mapOf(
                                        "backend_path" to "libQnnHtp.so",
                                        "enable_htp_fp16_precision" to "1",
                                        "htp_performance_mode" to "burst",
                                    )
                                )
                            }
                            // Forces the NPU or GPU: no silent fallback to the CPU.
                            "NNAPI_FP16" ->
                                addNnapi(
                                    java.util.EnumSet.of(
                                        ai.onnxruntime.providers.NNAPIFlags.USE_FP16,
                                        ai.onnxruntime.providers.NNAPIFlags.CPU_DISABLED,
                                    )
                                )
                        }
                    }
                val session =
                    try {
                        started = System.nanoTime()
                        env.createSession(model.path, options)
                    } catch (error: Exception) {
                        report("${model.name} $provider: unavailable (${error.message?.take(600)})")
                        continue
                    }
                val loadMs = (System.nanoTime() - started) / 1e6
                val name = session.inputNames.first()
                // Models differ in input size (MobileCLIP 256, SigLIP 2 224).
                val side =
                    (session.inputInfo.getValue(name).info as ai.onnxruntime.TensorInfo).shape[2].toInt().takeIf { it > 0 } ?: 256
                val modelInputs = if (side == 256) inputs else thumbnails.map { pixels(it, side) }
                try {
                    var dims = 0
                    fun run(batch: List<FloatBuffer>) {
                        val buffer = FloatBuffer.allocate(batch.size * 3 * side * side)
                        batch.forEach { buffer.put(it.duplicate().rewind() as FloatBuffer) }
                        buffer.rewind()
                        OnnxTensor.createTensor(env, buffer, longArrayOf(batch.size.toLong(), 3, side.toLong(), side.toLong())).use { tensor ->
                            session.run(mapOf(name to tensor)).use { result ->
                                val value = result[0].value
                                @Suppress("UNCHECKED_CAST")
                                dims = (value as Array<FloatArray>)[0].size
                            }
                        }
                    }
                    repeat(3) { run(listOf(modelInputs[it])) }
                    started = System.nanoTime()
                    modelInputs.forEach { run(listOf(it)) }
                    val single = (System.nanoTime() - started) / 1e6 / SAMPLE
                    val batched =
                        try {
                            started = System.nanoTime()
                            modelInputs.chunked(8).forEach(::run)
                            (System.nanoTime() - started) / 1e6 / SAMPLE
                        } catch (_: Exception) {
                            Double.NaN
                        }
                    val perPhoto = minOf(single, if (batched.isNaN()) single else batched)
                    val total = (thumbMs + perPhoto) * 35_154 / 1000 / 60
                    report(
                        "%s %s: load %.0f ms, %.1f ms/photo (batch of 8: %.1f), %d-d vector. All 35,154 photos: about %.0f min"
                            .format(model.name, provider, loadMs, single, batched, dims, total)
                    )
                } catch (error: Exception) {
                    report("${model.name} $provider: failed (${error.message?.take(80)})")
                } finally {
                    session.close()
                }
            }
        }
        File(dir, "results.txt").writeText(out.toString())
    }

    private fun pixels(source: Bitmap, side: Int = 256): FloatBuffer {
        val scale = side.toFloat() / minOf(source.width, source.height)
        val scaled =
            Bitmap.createScaledBitmap(
                source.copy(Bitmap.Config.ARGB_8888, false),
                maxOf(side, (source.width * scale).toInt()),
                maxOf(side, (source.height * scale).toInt()),
                true,
            )
        val x = (scaled.width - side) / 2
        val y = (scaled.height - side) / 2
        val argb = IntArray(side * side)
        scaled.getPixels(argb, 0, side, x, y, side, side)
        val buffer = FloatBuffer.allocate(3 * side * side)
        for (channel in 0 until 3) {
            val shift = 16 - channel * 8
            for (p in argb) buffer.put(((p shr shift) and 255) / 255f)
        }
        buffer.rewind()
        return buffer
    }

    companion object {
        const val SAMPLE = 120
        const val PIPELINE = 600
    }
}
