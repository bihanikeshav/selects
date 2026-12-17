package app.selects.mobile.ml

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.util.Log
import java.io.File
import java.nio.FloatBuffer
import java.nio.IntBuffer

internal class OrtEngine(
    private val session: OrtSession,
    override val accelerator: Accelerator,
    override val loadMs: Double,
) : Engine {
    private val env = OrtEnvironment.getEnvironment()
    private val name = session.inputNames.first()
    private val shape = (session.inputInfo.getValue(name).info as TensorInfo).shape

    override fun run(input: FloatArray): FloatArray =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape).use { tensor -> first(tensor) }

    override fun runTokens(ids: IntArray): FloatArray =
        OnnxTensor.createTensor(env, IntBuffer.wrap(ids), shape).use { tensor -> first(tensor) }

    private fun first(tensor: OnnxTensor): FloatArray =
        session.run(mapOf(name to tensor)).use { result ->
            val value = result[0].value
            @Suppress("UNCHECKED_CAST")
            when (value) {
                is Array<*> -> (value as Array<FloatArray>)[0]
                is FloatArray -> value
                else -> error("Unexpected output ${value?.javaClass}")
            }
        }

    override fun close() = session.close()

    companion object {
        fun open(context: Context, spec: ModelSpec, file: File, accelerator: Accelerator): Engine {
            val env = OrtEnvironment.getEnvironment()
            val started = System.nanoTime()
            fun options(compileTo: File?) =
                OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(CPU_THREADS)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    if (accelerator == Accelerator.NPU) {
                        addConfigEntry("session.disable_cpu_ep_fallback", "1")
                        if (compileTo != null) {
                            addConfigEntry("ep.context_enable", "1")
                            // One self-contained file, so a rename moves all of it.
                            addConfigEntry("ep.context_embed_mode", "1")
                            addConfigEntry("ep.context_file_path", compileTo.path)
                        }
                        addQnn(
                            mapOf(
                                "backend_path" to "libQnnHtp.so",
                                // Sustained, not burst: library reads run for minutes, and burst holds the NPU at peak clocks.
                                "htp_performance_mode" to "sustained_high_performance",
                                "enable_htp_fp16_precision" to "1",
                            )
                        )
                    }
                }
            fun done(session: OrtSession) = OrtEngine(session, accelerator, (System.nanoTime() - started) / 1e6)
            when (accelerator) {
                Accelerator.NPU -> Engines.prepareQualcomm(context)
                Accelerator.GPU -> error("ONNX models use the NPU or CPU")
                Accelerator.CPU -> return done(env.createSession(file.path, options(null)))
            }
            // Compiling for the NPU takes seconds; keep the compiled graph beside the model.
            val dir = file.parentFile!!
            val compiled = File(dir, file.nameWithoutExtension + "_npu_ctx.onnx")
            val temp = File(dir, file.nameWithoutExtension + "_npu_ctx.tmp.onnx")
            temp.delete() // left by a compile that died
            if (compiled.isFile && compiled.length() > 0) {
                try {
                    return done(env.createSession(compiled.path, options(null)))
                } catch (error: Throwable) {
                    // Partial or corrupt (an older, non-atomic write): drop it and compile again.
                    Log.w("SelectsEngine", "${spec.id}: compiled NPU graph unusable, recompiling: ${error.message}")
                    compiled.delete()
                }
            } else compiled.delete()
            // A model shipped already compiled (an EPContext stub beside model.bin) loads as is.
            val precompiled = file.length() < 65_536 && file.readBytes().decodeToString().contains("EPContext")
            val session = env.createSession(file.path, options(if (precompiled) null else temp))
            // Written to a temp file, then moved into place in one step: never a half-written graph.
            if (!precompiled && temp.isFile && temp.length() > 0) {
                if (!temp.renameTo(compiled)) temp.delete()
            } else temp.delete()
            return done(session)
        }
    }
}
