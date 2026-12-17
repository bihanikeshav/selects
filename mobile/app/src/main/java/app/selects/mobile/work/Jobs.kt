package app.selects.mobile.work

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import app.selects.mobile.faces.FaceWorker
import app.selects.mobile.ml.ModelDownloadWorker
import app.selects.mobile.ml.SmartsWorker
import java.util.UUID
import kotlin.reflect.KClass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import app.selects.mobile.AnalysisWorker
import app.selects.mobile.GalleryScanWorker
import app.selects.mobile.LookWorker
import app.selects.mobile.PhotoShrinkWorker
import app.selects.mobile.RawConvertWorker
import app.selects.mobile.TextWorker
import app.selects.mobile.VideoShrinkWorker

/** The work in the background: what runs now, what waits and for what, and when each last did something. */
object Jobs {
    /** [key] is stored, so it stays. [pausable]: stops with Pause; what the owner started by hand does not. */
    class Kind(val key: String, val name: String, val worker: KClass<out CoroutineWorker>, val pausable: Boolean = true)

    val KINDS =
        listOf(
            Kind("scan", "Find new photos", GalleryScanWorker::class),
            Kind("analysis", "Check new photos", AnalysisWorker::class),
            Kind("smarts", "Photo quality and search", SmartsWorker::class),
            Kind("faces", "Find faces", FaceWorker::class),
            Kind("looks", "Focus and light", LookWorker::class),
            Kind("text", "Read text in photos", TextWorker::class),
            Kind("videos", "Make videos smaller", VideoShrinkWorker::class, pausable = false),
            Kind("photos", "Make photos smaller", PhotoShrinkWorker::class, pausable = false),
            Kind("raws", "Save RAW files as JPEG", RawConvertWorker::class, pausable = false),
            Kind("models", "Download models", ModelDownloadWorker::class, pausable = false),
        )

    enum class State { RUNNING, COOLING, WAITING, IDLE }

    /** One piece of work as WorkManager holds it; several models can be fetched at once. */
    class Info(val key: String, val id: UUID, val state: WorkInfo.State, val needs: Constraints = Constraints.NONE)

    data class Step(val done: Int, val total: Int, val cooling: Boolean)

    /** [detail] is what the page says under the name; [last] when it last did something, 0 for never. */
    data class Row(val key: String, val name: String, val state: State, val detail: String?, val fraction: Float?, val last: Long, val pausable: Boolean)

    /** [celsius] is the temperature of the battery. */
    data class Now(val rows: List<Row>, val paused: Boolean, val celsius: Float?) {
        val running = rows.filter { it.state == State.RUNNING || it.state == State.COOLING }
        val waiting = rows.filter { it.state == State.WAITING }
        val earlier = rows.filter { it.state == State.IDLE && it.last > 0 }.sortedByDescending { it.last }

        /** One word for all of it. */
        val word: String
            get() =
                when {
                    running.any { it.state == State.RUNNING } -> "Working"
                    paused -> "Paused"
                    running.isNotEmpty() || waiting.isNotEmpty() -> "Waiting"
                    else -> "Done"
                }
    }

    /** What the phone offers at this moment. */
    data class Phone(val charging: Boolean, val low: Boolean, val wifi: Boolean, val celsius: Float?)

    private const val PREFS = "job-times"
    private const val SAVE_MS = 10_000L
    private const val LOOK_MS = 3_000L
    private const val LOW = 15
    private val steps = MutableStateFlow<Map<UUID, Step>>(emptyMap())
    private val saved = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** A job says how far it is. [title] is the one in its notification. */
    fun note(worker: CoroutineWorker, title: String, done: Int, total: Int) {
        val key = KINDS.firstOrNull { it.worker.isInstance(worker) }?.key ?: return
        steps.update { it + (worker.id to Step(done, total, title == Heat.WAITING)) }
        val now = System.currentTimeMillis()
        if (now - (saved[key] ?: 0) < SAVE_MS && (total <= 0 || done < total)) return
        saved[key] = now
        worker.applicationContext.getSharedPreferences(PREFS, 0).edit().putLong(key, now).apply()
    }

    fun watch(context: Context): Flow<Now> {
        val names = KINDS.map { it.worker.java.name }
        val phone = flow { while (true) { emit(phone(context)); delay(LOOK_MS) } }
        // WorkManager marks each job with the name of its class.
        return combine(WorkManager.getInstance(context).getWorkInfosFlow(WorkQuery.fromTags(names)), steps, phone) { infos, steps, phone ->
                val times = context.getSharedPreferences(PREFS, 0)
                now(infos.flatMap { i -> KINDS.filter { it.worker.java.name in i.tags }.map { Info(it.key, i.id, i.state, i.constraints) } }, steps, phone, Work.paused(context)) { times.getLong(it, 0) }
            }
            .flowOn(Dispatchers.Default)
    }

    internal fun now(infos: List<Info>, steps: Map<UUID, Step>, phone: Phone, paused: Boolean, last: (String) -> Long): Now {
        val rows =
            KINDS.map { kind ->
                val mine = infos.filter { it.key == kind.key }
                val active = mine.filter { it.state == WorkInfo.State.RUNNING }
                val step = active.mapNotNull { steps[it.id] }.takeIf { it.isNotEmpty() }?.let { s -> Step(s.sumOf { it.done }, s.sumOf { it.total }, s.all { it.cooling }) }
                val queued = mine.firstOrNull { it.state == WorkInfo.State.ENQUEUED } ?: mine.firstOrNull { it.state == WorkInfo.State.BLOCKED }
                fun row(state: State, detail: String?, fraction: Float? = null) = Row(kind.key, kind.name, state, detail, fraction, last(kind.key), kind.pausable)
                when {
                    active.isNotEmpty() -> {
                        val far = step?.takeIf { it.total > 0 }
                        val count = far?.let { if (kind.key == "models") "${it.done * 100 / it.total}%" else "%,d of %,d".format(it.done, it.total) }
                        val cooling = step?.cooling == true
                        row(if (cooling) State.COOLING else State.RUNNING, if (cooling) listOfNotNull(count, Heat.WAITING).joinToString(". ") else count, far?.let { (it.done.toFloat() / it.total).coerceIn(0f, 1f) })
                    }
                    queued != null -> row(State.WAITING, if (paused && kind.pausable) "Paused" else reason(queued.needs, phone))
                    else -> row(State.IDLE, null)
                }
            }
        return Now(rows, paused, phone.celsius)
    }

    private fun reason(needs: Constraints, phone: Phone): String =
        when {
            needs.requiresCharging() && !phone.charging -> "Waits for the charger"
            needs.requiresBatteryNotLow() && phone.low -> "Waits until the battery is fuller"
            needs.requiredNetworkType == NetworkType.UNMETERED && !phone.wifi -> "Waits for Wi-Fi"
            else -> "Waits for its turn"
        }

    private fun phone(context: Context): Phone {
        val battery = runCatching { ContextCompat.registerReceiver(context, null, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED) }.getOrNull()
        val charging = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val level = battery?.let { it.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) * 100 / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1) } ?: 100
        val celsius = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)?.takeIf { it > 0 }?.let { it / 10f }
        val wifi =
            runCatching {
                    val net = context.getSystemService(ConnectivityManager::class.java)
                    net.getNetworkCapabilities(net.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
                }
                .getOrDefault(true)
        return Phone(charging, !charging && level <= LOW, wifi, celsius)
    }
}

/** The job begins: it shows in Settings, and in a notification when Android allows one. */
suspend fun CoroutineWorker.begin(title: String, done: Int, total: Int, notification: Int = Work.PROGRESS_ID): Boolean {
    Jobs.note(this, title, done, total)
    return tryForeground(Work.progress(applicationContext, title, done, total, notification))
}

/** How far the job is, in Settings and, with [foreground], in its notification. */
suspend fun CoroutineWorker.report(foreground: Boolean, title: String, done: Int, total: Int, notification: Int = Work.PROGRESS_ID) {
    Jobs.note(this, title, done, total)
    if (foreground) setForeground(Work.progress(applicationContext, title, done, total, notification))
}

/** Until when the job may run: no end in the foreground, else 9 minutes, then it is retried. */
fun deadline(foreground: Boolean): Long = if (foreground) Long.MAX_VALUE else System.currentTimeMillis() + 540_000

/** [Heat.rest] between two pieces of work; while the phone cools, the notification says so. */
suspend fun CoroutineWorker.restReporting(
    foreground: Boolean,
    title: String,
    done: Int,
    total: Int,
    workedMs: Long,
    until: Long = Long.MAX_VALUE,
    stop: () -> Boolean = { Work.paused(applicationContext) },
    notification: Int = Work.PROGRESS_ID,
) = Heat.rest(applicationContext, workedMs, until, stop) { hot -> report(foreground, if (hot) Heat.WAITING else title, done, total, notification) }

/** Progress is written at most every [ms]. */
class Throttle(val ms: Long = 700) {
    @PublishedApi internal var last = 0L

    /** Runs [block] when [ms] have passed since it last ran, or when [now]. */
    inline fun every(now: Boolean = false, block: () -> Unit) {
        if (System.currentTimeMillis() - last > ms || now) {
            block()
            last = System.currentTimeMillis()
        }
    }
}
