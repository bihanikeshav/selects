package app.selects.mobile.ml

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.annotation.VisibleForTesting
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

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
