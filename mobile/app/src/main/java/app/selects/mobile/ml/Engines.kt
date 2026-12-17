package app.selects.mobile.ml

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File

enum class Accelerator {
    NPU,
    GPU,
    CPU,
}

/** One loaded model. Inputs are flat arrays in the model's own layout. */
interface Engine : AutoCloseable {
    val accelerator: Accelerator
    val loadMs: Double

    fun run(input: FloatArray): FloatArray

    fun runTokens(ids: IntArray): FloatArray = throw UnsupportedOperationException("Not a text model")
}

/**
 * Opens models on the best available processor: Qualcomm's NPU, then the GPU, then the CPU.
 * An accelerator that fails is skipped, never silently mixed in, so speeds are honest.
 */
object Engines {
    private const val TAG = "SelectsEngine"

    /** Android names the chip's maker from 12 on; before that, Qualcomm phones say "qcom" as their hardware. */
    fun qualcomm(): Boolean =
        if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER.equals("QTI", true) || Build.SOC_MODEL.startsWith("SM", true)
        else Build.HARDWARE.equals("qcom", true)

    /** The chip's own name, like "SM8650"; empty before Android 12, which does not say. */
    fun socModel(): String = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL.takeIf { it != Build.UNKNOWN }.orEmpty() else ""

    fun chip(): String = if (Build.VERSION.SDK_INT >= 31) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else Build.HARDWARE

    fun open(context: Context, spec: ModelSpec, file: File, prefer: List<Accelerator> = spec.processors): Engine {
        // A chip that became usable since the model was kept (its files arrived, the owner turned it
        // back on) gets its try; a model installed again is loaded again. The old one closes when idle.
        val key = key(spec.id, spec.version, file, eligible(context, spec, file, prefer))
        Kept.take(key)?.let { return it }
        return Kept.keep(key, load(context, spec, file, prefer))
    }

    private fun load(context: Context, spec: ModelSpec, file: File, prefer: List<Accelerator>): Engine {
        val errors = mutableListOf<String>()
        for (accelerator in allowed(prefer, NpuGuard.unsafe(context, spec.id), NpuGuard.unsafe(context, spec.id + NpuGuard.GPU))) {
            if (accelerator != Accelerator.CPU && !qualcomm() && spec.runtime == "onnx") continue
            // The app's way to an AI chip is Qualcomm's; asking another phone for it only wastes time.
            if (accelerator == Accelerator.NPU && !ChipFiles.usable(context)) continue
            // Not here yet is no failure of the chip: nothing is noted against it.
            if (accelerator == Accelerator.NPU && ChipFiles.missing(context)) {
                errors += "$accelerator: its files are not here yet"
                continue
            }
            if (accelerator == Accelerator.GPU && rejected(context, spec, file)) {
                errors += "$accelerator: $DIFFERS"
                continue
            }
            try {
                fun openOn(): Engine =
                    when (spec.runtime) {
                        "onnx" -> OrtEngine.open(context, spec, file, accelerator)
                        "tflite" -> LiteRtEngine.open(context, file, accelerator)
                        else -> error("Unknown runtime ${spec.runtime}")
                    }
                // Loading on a special chip goes one at a time app-wide and is guarded against a crash.
                // The first run is part of it: a driver can accept a model and still fall over running it.
                return when (accelerator) {
                    Accelerator.NPU -> NpuGuard.compile(context, spec.id) { proven(openOn(), spec.input) }
                    Accelerator.GPU -> NpuGuard.compile(context, spec.id + NpuGuard.GPU) { agreed(context, spec, file, proven(openOn(), spec.input)) }
                    Accelerator.CPU -> openOn()
                }
            } catch (error: Throwable) {
                Log.w(TAG, "${spec.id} on $accelerator failed: ${error.message}")
                errors += "$accelerator: ${error.message?.take(120)}"
            }
        }
        throw IllegalStateException("No processor could run ${spec.name}. ${errors.joinToString("; ")}")
    }

    /** What a kept model is found by: the model, its file as installed now, and the processors it may use now. */
    internal fun key(id: String, version: String, file: File, eligible: List<Accelerator>) =
        "$id|$version|${file.absolutePath}|${file.length()}|${file.lastModified()}|$eligible"

    /** The processors [load] would try now, without trying them. */
    private fun eligible(context: Context, spec: ModelSpec, file: File, prefer: List<Accelerator>): List<Accelerator> =
        allowed(prefer, NpuGuard.unsafe(context, spec.id), NpuGuard.unsafe(context, spec.id + NpuGuard.GPU)).filter {
            when (it) {
                Accelerator.NPU -> ChipFiles.usable(context) && !ChipFiles.missing(context)
                Accelerator.GPU -> !rejected(context, spec, file)
                Accelerator.CPU -> true
            }
        }

    /** The processors to try: a chip drops out for a model that once took the app down there. */
    internal fun allowed(prefer: List<Accelerator>, npuUnsafe: Boolean, gpuUnsafe: Boolean = false): List<Accelerator> =
        prefer.filterNot { (it == Accelerator.NPU && npuUnsafe) || (it == Accelerator.GPU && gpuUnsafe) }

    /** [engine] after one run on an empty input; closed again when that fails. */
    private fun proven(engine: Engine, input: InputSpec): Engine =
        closeOnFailure(engine) {
            val answer =
                if (input.kind == "tokens") engine.runTokens(IntArray(input.length.coerceAtLeast(1)))
                else if (input.width > 0 && input.height > 0) engine.run(FloatArray(3 * input.width * input.height) { 0.5f })
                else null
            check(answer == null || answer.all { it.isFinite() }) { "Its answers are not numbers" }
            engine
        }

    /** [block]'s answer; [engine] is closed when it throws. */
    private inline fun closeOnFailure(engine: Engine, block: () -> Engine): Engine =
        try {
            block()
        } catch (error: Throwable) {
            runCatching { engine.close() }
            throw error
        }

    /**
     * Graphics chips differ, and one can run a model fast and answer nonsense. The first time a model
     * runs on this phone's, its answer to a made-up picture is held against the main processor's. The
     * verdict is kept for as long as the model's file stays the same.
     */
    private fun agreed(context: Context, spec: ModelSpec, file: File, engine: Engine): Engine {
        val input = spec.input
        if (input.kind == "tokens" || input.width <= 0 || input.height <= 0) return engine
        val prefs = verdicts(context)
        val key = verdictKey(spec, file)
        return closeOnFailure(engine) {
            if (!prefs.contains(key)) {
                val picture = pattern(input.width, input.height)
                val fast = engine.run(picture)
                val sure = LiteRtEngine.open(context, file, Accelerator.CPU).use { it.run(picture) }
                prefs.edit().putBoolean(key, agree(fast, sure)).apply()
            }
            check(prefs.getBoolean(key, false)) { DIFFERS }
            engine
        }
    }

    private const val DIFFERS = "Its answers differ from the main processor's"

    private fun verdicts(context: Context) = context.applicationContext.getSharedPreferences("answers", Context.MODE_PRIVATE)

    private fun verdictKey(spec: ModelSpec, file: File) = "${spec.id}|${spec.version}|${file.length()}"

    /** Found wanting before: not even loaded again. */
    private fun rejected(context: Context, spec: ModelSpec, file: File) = !verdicts(context).getBoolean(verdictKey(spec, file), true)

    /** Slopes, stripes and blocks of colour: something for every part of a model to react to. */
    internal fun pattern(width: Int, height: Int) =
        FloatArray(3 * width * height) { i ->
            val p = i % (width * height)
            val x = p % width / width.toFloat()
            val y = p / width / height.toFloat()
            when (i / (width * height)) {
                0 -> x
                1 -> if ((x * 8).toInt() % 2 == (y * 8).toInt() % 2) 0.85f else 0.15f
                else -> (0.5 + 0.5 * kotlin.math.sin(40.0 * x * y)).toFloat()
            }
        }

    /** The same answer, give or take what half-precision numbers cost. A short answer is compared value by value, a long one by how far it is off as a whole, in direction and in size. */
    internal fun agree(fast: FloatArray, sure: FloatArray): Boolean {
        if (fast.size != sure.size || fast.any { !it.isFinite() }) return false
        if (fast.size < 16) return fast.indices.all { kotlin.math.abs(fast[it] - sure[it]) <= 0.05f * maxOf(1f, kotlin.math.abs(sure[it])) }
        var off = 0.0
        var size = 0.0
        for (i in fast.indices) {
            off += (fast[i].toDouble() - sure[i]).let { it * it }
            size += sure[i].toDouble() * sure[i]
        }
        return kotlin.math.sqrt(off) <= 0.25 * kotlin.math.sqrt(size)
    }

    /** Qualcomm's DSP loads its helper libraries from the folder named here, which is returned. */
    internal fun prepareQualcomm(context: Context): String {
        val libs = ChipFiles.folder(context)
        android.system.Os.setenv("ADSP_LIBRARY_PATH", "$libs;/vendor/lib/rfsa/adsp;/vendor/dsp/cdsp;/system/lib/rfsa/adsp;/dsp", true)
        return libs
    }
}

/** Threads a model on the CPU may use: two leave the phone room to stay quick while photos are read. */
internal const val CPU_THREADS = 2
