package app.selects.mobile.ml

import android.content.Context
import com.qualcomm.qti.QnnDelegate
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.GpuDelegate

internal class LiteRtEngine(
    private val interpreter: Interpreter,
    private val delegate: AutoCloseable?,
    override val accelerator: Accelerator,
    override val loadMs: Double,
) : Engine {
    private val input = ByteBuffer.allocateDirect(interpreter.getInputTensor(0).numBytes()).order(ByteOrder.nativeOrder())
    private val output = ByteBuffer.allocateDirect(interpreter.getOutputTensor(0).numBytes()).order(ByteOrder.nativeOrder())

    override fun run(input: FloatArray): FloatArray {
        this.input.rewind()
        this.input.asFloatBuffer().put(input)
        return invoke()
    }

    override fun runTokens(ids: IntArray): FloatArray {
        input.rewind()
        input.asIntBuffer().put(ids)
        return invoke()
    }

    private fun invoke(): FloatArray {
        input.rewind()
        output.rewind()
        interpreter.run(input, output)
        output.rewind()
        return FloatArray(output.capacity() / 4).also { output.asFloatBuffer().get(it) }
    }

    override fun close() {
        interpreter.close()
        delegate?.close()
    }

    companion object {
        /** On the graphics chip the model gets a thread of its own, which every later call goes through ([OwnThread]). */
        fun open(context: Context, file: File, accelerator: Accelerator): Engine =
            if (accelerator == Accelerator.GPU) OwnThread.open(file.nameWithoutExtension) { load(context, file, accelerator) }
            else load(context, file, accelerator)

        private fun load(context: Context, file: File, accelerator: Accelerator): Engine {
            val started = System.nanoTime()
            val options = Interpreter.Options().setNumThreads(CPU_THREADS)
            val delegate: AutoCloseable? =
                when (accelerator) {
                    Accelerator.NPU -> {
                        require(Engines.qualcomm()) { "No Qualcomm NPU" }
                        val libs = Engines.prepareQualcomm(context)
                        QnnDelegate(
                                QnnDelegate.Options().apply {
                                    setBackendType(QnnDelegate.Options.BackendType.HTP_BACKEND)
                                    setSkelLibraryDir(libs)
                                    setHtpPrecision(QnnDelegate.Options.HtpPrecision.HTP_PRECISION_FP16)
                                    setHtpPerformanceMode(QnnDelegate.Options.HtpPerformanceMode.HTP_PERFORMANCE_SUSTAINED_HIGH_PERFORMANCE)
                                    setCacheDir(File(context.cacheDir, "qnn").apply { mkdirs() }.path)
                                    setModelToken(file.name + file.length())
                                }
                            )
                            .also { options.addDelegate(it) }
                    }
                    Accelerator.GPU -> GpuDelegate().also { options.addDelegate(it) }
                    Accelerator.CPU -> null
                }
            return try {
                LiteRtEngine(Interpreter(file, options), delegate, accelerator, (System.nanoTime() - started) / 1e6)
            } catch (error: Throwable) {
                delegate?.close()
                throw error
            }
        }
    }
}
