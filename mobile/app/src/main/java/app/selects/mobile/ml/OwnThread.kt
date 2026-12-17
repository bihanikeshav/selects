package app.selects.mobile.ml

import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

/**
 * A model on the graphics chip is opened, run and closed on one thread of its own. The graphics
 * driver ties a loaded model to the thread that loaded it; a kept model is used by whichever job
 * comes next, each on threads of its own, so every call is handed to the model's thread instead.
 */
internal class OwnThread private constructor(private val thread: java.util.concurrent.ExecutorService) : Engine {
    private lateinit var engine: Engine
    override val accelerator get() = engine.accelerator
    override val loadMs get() = engine.loadMs

    override fun run(input: FloatArray): FloatArray = on { engine.run(input) }

    override fun runTokens(ids: IntArray): FloatArray = on { engine.runTokens(ids) }

    override fun close() {
        try {
            on { engine.close() }
        } finally {
            thread.shutdown()
        }
    }

    /** [block] on the model's thread; its failure is thrown here as it is. */
    private fun <T> on(block: () -> T): T =
        try {
            thread.submit<T> { block() }.get()
        } catch (error: ExecutionException) {
            throw error.cause ?: error
        }

    companion object {
        /** The engine [open] makes, opened on a new thread that runs and closes it from then on. */
        fun open(name: String, open: () -> Engine): Engine {
            val owner = OwnThread(Executors.newSingleThreadExecutor { r -> Thread(r, "model-$name").apply { isDaemon = true } })
            try {
                owner.engine = owner.on(open)
            } catch (error: Throwable) {
                owner.thread.shutdown()
                throw error
            }
            return owner
        }
    }
}
