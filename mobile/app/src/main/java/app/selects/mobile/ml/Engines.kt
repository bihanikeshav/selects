package app.selects.mobile.ml

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.os.Build
import android.util.Log
import com.qualcomm.qti.QnnDelegate
import androidx.annotation.VisibleForTesting
import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.GpuDelegate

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
        val key = "${spec.id}|${spec.version}|${file.absolutePath}|$prefer"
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
                fun load(): Engine =
                    when (spec.runtime) {
                        "onnx" -> OrtEngine.open(context, spec, file, accelerator)
                        "tflite" -> LiteRtEngine.open(context, file, accelerator)
                        else -> error("Unknown runtime ${spec.runtime}")
                    }
                // Loading on a special chip goes one at a time app-wide and is guarded against a crash.
                // The first run is part of it: a driver can accept a model and still fall over running it.
                return when (accelerator) {
                    Accelerator.NPU -> NpuGuard.compile(context, spec.id) { proven(load(), spec.input) }
                    Accelerator.GPU -> NpuGuard.compile(context, spec.id + NpuGuard.GPU) { agreed(context, spec, file, proven(load(), spec.input)) }
                    Accelerator.CPU -> load()
                }
            } catch (error: Throwable) {
                Log.w(TAG, "${spec.id} on $accelerator failed: ${error.message}")
                errors += "$accelerator: ${error.message?.take(120)}"
            }
        }
        throw IllegalStateException("No processor could run ${spec.name}. ${errors.joinToString("; ")}")
    }

    /** The processors to try: a chip drops out for a model that once took the app down there. */
    internal fun allowed(prefer: List<Accelerator>, npuUnsafe: Boolean, gpuUnsafe: Boolean = false): List<Accelerator> =
        prefer.filterNot { (it == Accelerator.NPU && npuUnsafe) || (it == Accelerator.GPU && gpuUnsafe) }

    /** [engine] after one run on an empty input; closed again when that fails. */
    private fun proven(engine: Engine, input: InputSpec): Engine =
        try {
            val answer =
                if (input.kind == "tokens") engine.runTokens(IntArray(input.length.coerceAtLeast(1)))
                else if (input.width > 0 && input.height > 0) engine.run(FloatArray(3 * input.width * input.height) { 0.5f })
                else null
            check(answer == null || answer.all { it.isFinite() }) { "Its answers are not numbers" }
            engine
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
        try {
            if (!prefs.contains(key)) {
                val picture = pattern(input.width, input.height)
                val fast = engine.run(picture)
                val sure = LiteRtEngine.open(context, file, Accelerator.CPU).use { it.run(picture) }
                prefs.edit().putBoolean(key, agree(fast, sure)).apply()
            }
            check(prefs.getBoolean(key, false)) { DIFFERS }
            return engine
        } catch (error: Throwable) {
            runCatching { engine.close() }
            throw error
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

/**
 * Keeps the NPU, and the graphics chip on phones that use that, from taking the phone down (a Snapdragon 8 Gen 3 rebooted when every model compiled
 * for the HTP at once).
 *  - [gate]: one NPU session compile/open at a time across the whole app (speed test, workers,
 *    search). Runs on sessions that are already open are not held up.
 *  - A crash marker: before a compile, "npu_attempt:<id>" is committed synchronously, and cleared
 *    on success or a caught failure. A marker still there when the app next starts means the
 *    process (or the phone) died mid-compile: that model is marked NPU-unsafe and runs elsewhere
 *    until the owner re-enables it in Models & health. It cannot crash the phone twice in a row.
 */
/**
 * Models loaded on the AI or graphics chip stay loaded while they are in use and for [IDLE_MS] after.
 * Closing the last one shuts the chip's session down, and the next pass started it up again within a
 * second: on a Snapdragon 8 Gen 3 the phone went down just after that, five times in a day. Users
 * share one loaded model; runs on it take turns. Models on the main processor close as before.
 */
internal object Kept {
    const val IDLE_MS = 5 * 60_000L

    private class Entry(val engine: Engine) {
        var users = 0
        var lastUsed = 0L
    }

    private val entries = HashMap<String, Entry>()
    private val sweeper =
        java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "kept-models").apply { isDaemon = true } }

    @Synchronized
    fun take(key: String): Engine? = entries[key]?.let { it.users++; Handle(key, it.engine) }

    /** [engine] for its first user; on the main processor it is handed over as it is. */
    @Synchronized
    fun keep(key: String, engine: Engine): Engine {
        if (engine.accelerator == Accelerator.CPU) return engine
        entries[key]?.let { // Loaded meanwhile by another user: that one is kept.
            runCatching { engine.close() }
            it.users++
            return Handle(key, it.engine)
        }
        entries[key] = Entry(engine).also { it.users = 1 }
        return Handle(key, engine)
    }

    @Synchronized
    private fun release(key: String) {
        val entry = entries[key] ?: return
        entry.users--
        entry.lastUsed = System.currentTimeMillis()
        if (entry.users == 0) sweeper.schedule({ sweep() }, IDLE_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    @Synchronized
    internal fun sweep(now: Long = System.currentTimeMillis()) {
        val idle = entries.filterValues { it.users == 0 && now - it.lastUsed >= IDLE_MS }
        idle.forEach { (key, entry) ->
            entries.remove(key)
            runCatching { entry.engine.close() }
        }
    }

    @Synchronized
    internal fun loaded(): Int = entries.size

    private class Handle(private val key: String, private val engine: Engine) : Engine {
        private val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        override val accelerator get() = engine.accelerator
        override val loadMs get() = engine.loadMs

        override fun run(input: FloatArray): FloatArray = synchronized(engine) { engine.run(input) }

        override fun runTokens(ids: IntArray): FloatArray = synchronized(engine) { engine.runTokens(ids) }

        override fun close() {
            if (closed.compareAndSet(false, true)) release(key)
        }
    }
}

/** Threads a model on the CPU may use: two leave the phone room to stay quick while photos are read. */
internal const val CPU_THREADS = 2

object NpuGuard {
    private const val PREFS = "npu_guard"
    private const val ATTEMPT = "npu_attempt:"
    private const val UNSAFE = "npu_unsafe"
    /** Added to a model's id for its tries on the graphics chip, which are counted apart. */
    const val GPU = "@gpu"

    /** Fair, so a worker waiting for the NPU is not starved by a burst of opens. */
    internal val gate = ReentrantLock(true)
    @Volatile private var recovered = false

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Runs [block] (an NPU compile/open for [modelId]) under the gate and the crash marker. */
    fun <T> compile(context: Context, modelId: String, block: () -> T): T =
        gate.withLock {
            recover(context)
            // The process id, so the next start can ask Android why this process ended.
            prefs(context).edit().putInt(ATTEMPT + modelId, android.os.Process.myPid()).commit()
            try {
                block()
            } finally {
                prefs(context).edit().remove(ATTEMPT + modelId).commit()
            }
        }

    /**
     * Once per process, before any NPU attempt: markers left by a process that died become
     * NPU-unsafe models, unless Android says why it ended and that was not the chip (closed for
     * memory, swiped away, updated). Under the gate, so no attempt of this process is mistaken for one.
     */
    fun recover(context: Context) {
        if (recovered) return
        gate.withLock {
            if (recovered) return
            val p = prefs(context)
            val died = p.all.filterKeys { it.startsWith(ATTEMPT) }
            if (died.isNotEmpty()) {
                val reasons = if (Build.VERSION.SDK_INT >= 30) exitReasons(context) else emptyMap()
                val blamed = died.filter { (_, pid) -> blameChip((pid as? Int)?.let(reasons::get)) }.keys
                Log.w("SelectsEngine", "Died while loading ${died.keys}; chip turned off for $blamed")
                val unsafe = p.getStringSet(UNSAFE, emptySet()).orEmpty() + blamed.map { it.removePrefix(ATTEMPT) }
                p.edit().apply { died.keys.forEach(::remove) }.putStringSet(UNSAFE, unsafe).commit()
            }
            recovered = true
        }
    }

    /** Process id to why Android ended it, for this app's recent processes. */
    @androidx.annotation.RequiresApi(30)
    private fun exitReasons(context: Context): Map<Int, Int> =
        runCatching {
            context.getSystemService(android.app.ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 0).associate { it.pid to it.reason }
        }.getOrDefault(emptyMap())

    /**
     * Whether a process that died while loading a model on a chip ended because of it. Without
     * Android's word (the phone itself went down, or an older Android) the chip is blamed.
     */
    internal fun blameChip(reason: Int?): Boolean =
        when (reason) {
            android.app.ApplicationExitInfo.REASON_LOW_MEMORY,
            android.app.ApplicationExitInfo.REASON_USER_REQUESTED,
            android.app.ApplicationExitInfo.REASON_USER_STOPPED,
            android.app.ApplicationExitInfo.REASON_OTHER,
            android.app.ApplicationExitInfo.REASON_FREEZER,
            android.app.ApplicationExitInfo.REASON_PACKAGE_UPDATED,
            android.app.ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE,
            android.app.ApplicationExitInfo.REASON_PERMISSION_CHANGE,
            android.app.ApplicationExitInfo.REASON_DEPENDENCY_DIED -> false
            else -> true
        }

    fun unsafe(context: Context, modelId: String): Boolean {
        recover(context)
        return modelId in prefs(context).getStringSet(UNSAFE, emptySet()).orEmpty()
    }

    /** The models whose NPU use is off after a crash. */
    fun unsafeModels(context: Context): Set<String> {
        recover(context)
        return prefs(context).getStringSet(UNSAFE, emptySet()).orEmpty().toSet()
    }

    /** The owner's "Re-enable": try the NPU for [modelId] again. */
    fun reenable(context: Context, modelId: String) {
        val p = prefs(context)
        p.edit().putStringSet(UNSAFE, p.getStringSet(UNSAFE, emptySet()).orEmpty() - modelId).commit()
    }

    /** Tests: behave as a fresh process. */
    @VisibleForTesting
    internal fun newProcess() {
        recovered = false
    }
}

private class OrtEngine(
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

private class LiteRtEngine(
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
        fun open(context: Context, file: File, accelerator: Accelerator): Engine {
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
