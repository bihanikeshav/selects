package app.selects.mobile.ml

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

    /** Milliseconds that only go forward: a change of the phone's clock does not make a model look busy or idle. */
    internal fun now(): Long = System.nanoTime() / 1_000_000

    /** The kept model; it loaded no model now, so its load time is nothing. */
    @Synchronized
    fun take(key: String): Engine? = entries[key]?.let { it.users++; Handle(key, it.engine, fresh = false) }

    /** [engine] for its first user; on the main processor it is handed over as it is. */
    @Synchronized
    fun keep(key: String, engine: Engine): Engine {
        if (engine.accelerator == Accelerator.CPU) return engine
        entries[key]?.let { // Loaded meanwhile by another user: that one is kept.
            runCatching { engine.close() }
            it.users++
            return Handle(key, it.engine, fresh = false)
        }
        entries[key] = Entry(engine).also { it.users = 1 }
        return Handle(key, engine, fresh = true)
    }

    @Synchronized
    private fun release(key: String) {
        val entry = entries[key] ?: return
        entry.users--
        entry.lastUsed = now()
        if (entry.users == 0) sweeper.schedule({ sweep() }, IDLE_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    @Synchronized
    internal fun sweep(now: Long = now()) {
        val idle = entries.filterValues { it.users == 0 && now - it.lastUsed >= IDLE_MS }
        idle.forEach { (key, entry) ->
            entries.remove(key)
            runCatching { entry.engine.close() }
        }
    }

    private class Handle(private val key: String, private val engine: Engine, private val fresh: Boolean) : Engine {
        private val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        override val accelerator get() = engine.accelerator
        override val loadMs get() = if (fresh) engine.loadMs else 0.0

        override fun run(input: FloatArray): FloatArray = synchronized(engine) { engine.run(input) }

        override fun runTokens(ids: IntArray): FloatArray = synchronized(engine) { engine.runTokens(ids) }

        override fun close() {
            if (closed.compareAndSet(false, true)) release(key)
        }
    }
}
