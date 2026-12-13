package app.selects.mobile

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay

/**
 * Keeps long background work from heating the phone, most of all on a charger at night. Warm: work
 * half of the time. Hot: wait until the phone has cooled down.
 */
object Heat {
    enum class Level { COOL, WARM, HOT }

    /** Battery temperatures in °C. Batteries age faster above about 40; phones stop charging at about 45. */
    const val WARM = 38f
    const val HOT = 41f

    private const val CHECK_MS = 30_000L
    private const val MOST_REST_MS = 20_000L

    /**
     * [battery] in °C, null when not known; [status] as Android reports it, see [PowerManager.getCurrentThermalStatus].
     * [waiting]: hot a moment ago. Work goes on only once the phone is well below that, or it would start and stop all night.
     */
    fun level(battery: Float?, status: Int, waiting: Boolean = false): Level =
        when {
            status >= PowerManager.THERMAL_STATUS_MODERATE || (battery ?: 0f) >= if (waiting) WARM else HOT -> Level.HOT
            status >= PowerManager.THERMAL_STATUS_LIGHT || (battery ?: 0f) >= WARM -> Level.WARM
            else -> Level.COOL
        }

    fun now(context: Context, waiting: Boolean = false): Level {
        val battery =
            runCatching { ContextCompat.registerReceiver(context, null, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED) }
                .getOrNull()
                ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
                ?.takeIf { it > 0 }
                ?.let { it / 10f }
        val status = if (Build.VERSION.SDK_INT >= 29) runCatching { context.getSystemService(PowerManager::class.java).currentThermalStatus }.getOrDefault(0) else 0
        return level(battery, status, waiting)
    }

    /**
     * Between two pieces of work, the last of which took [workedMs]. Ends early when the work was paused
     * or [until] has come. [waiting] is told once, when the wait for cooling begins.
     */
    suspend fun rest(
        context: Context,
        workedMs: Long,
        until: Long = Long.MAX_VALUE,
        level: (Boolean) -> Level = { now(context, it) },
        sleep: suspend (Long) -> Unit = { delay(it) },
        waiting: suspend () -> Unit = {},
    ) {
        when (level(false)) {
            Level.COOL -> {}
            Level.WARM -> sleep(workedMs.coerceIn(0, MOST_REST_MS))
            Level.HOT -> {
                waiting()
                do sleep(CHECK_MS) while (!Work.paused(context) && System.currentTimeMillis() <= until && level(true) == Level.HOT)
            }
        }
    }

    /** The notification's title while waiting. */
    const val WAITING = "Waiting for the phone to cool"

}
