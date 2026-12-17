package app.selects.mobile

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf

const val SCAN_WORK = "selects-gallery-scan"
const val ANALYSIS_WORK = "selects-analysis"
const val SMARTS_WORK = "selects-smarts"

/** Starting, resuming and reporting background work. */
object Work {
    private const val PROGRESS_CHANNEL = "progress"
    private const val DONE_CHANNEL = "done"
    internal const val PROGRESS_ID = 1
    private const val DONE_ID = 2

    /** The model pass may run beside a scan, so it has its own progress notification. */
    const val SMARTS_NOTIFICATION = 3
    const val VIDEO_NOTIFICATION = 4
    const val TEXT_NOTIFICATION = 5
    const val LOOK_NOTIFICATION = 7

    fun scan(context: Context, deep: Boolean = false) {
        WorkManager.getInstance(context)
            .enqueueUniqueWork(
                SCAN_WORK,
                if (deep) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<GalleryScanWorker>()
                    .setInputData(workDataOf("deep" to deep))
                    .build(),
            )
    }

    fun analyze(context: Context) {
        WorkManager.getInstance(context)
            .enqueueUniqueWork(
                ANALYSIS_WORK,
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<AnalysisWorker>().build(),
            )
    }

    /**
     * Reads photos with the on-device models (quality, aesthetics, SigLIP embedding and tags).
     * Safe to call often: an already queued or running pass is kept, and a pass with nothing to
     * read finishes at once. Waits for the charger when the person asked for that. [after]: a pass
     * that is still running is not enough, as it stood aside; this one runs after it.
     */
    fun smarts(context: Context, after: Boolean = false) {
        if (paused(context)) return
        WorkManager.getInstance(context)
            .enqueueUniqueWork(
                SMARTS_WORK,
                if (after) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<app.selects.mobile.ml.SmartsWorker>()
                    .setConstraints(
                        androidx.work.Constraints.Builder()
                            .setRequiresCharging(AppSettings.chargingOnly(context))
                            .build()
                    )
                    .build(),
            )
    }

    /**
     * A queued job keeps the charger rule it was queued with. When "Only work while charging" changes,
     * and when the app opens, jobs waiting under the other rule are queued again with this one. A job
     * that is running is left alone; one queued after it is queued again after it. A face repair
     * ([app.selects.mobile.faces.Faces.again]) never waits for the charger and is kept as it is.
     * One check at a time, each reading the setting as it is then, so the last change wins.
     */
    fun matchCharging(context: Context) {
        val appContext = context.applicationContext
        reconciler.execute {
            runCatching {
                val manager = WorkManager.getInstance(appContext)
                val charging = AppSettings.chargingOnly(appContext)
                val faces = app.selects.mobile.faces.Faces
                class Job(val name: String, val start: (Boolean) -> Unit)
                val jobs = listOf(
                    Job(SMARTS_WORK) { after -> smarts(appContext, after) },
                    Job(LookWorker.WORK) { _ -> LookWorker.start(appContext) },
                    Job(faces.WORK) { after -> faces.start(appContext, after) },
                )
                for (job in jobs) {
                    val infos = manager.getWorkInfosForUniqueWork(job.name).get()
                    val queued = infos.map { Queued(it.state, it.constraints.requiresCharging(), faces.AGAIN_TAG in it.tags) }
                    when (val fix = chargingFix(queued, charging)) {
                        Fix.NONE -> continue
                        Fix.AFTER -> {
                            infos.filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }.forEach { manager.cancelWorkById(it.id).result.get() }
                            job.start(true)
                        }
                        Fix.AGAIN, Fix.REPLACE -> {
                            // The repair is queued again as it was: it waits for nothing, the pass after it for the charger.
                            if (fix == Fix.AGAIN && faces.again(appContext)) continue
                            manager.cancelUniqueWork(job.name).result.get()
                            job.start(false)
                        }
                    }
                }
            }
        }
    }

    private val reconciler = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "match-charging").apply { isDaemon = true } }

    /** One queued request of a job: its state, whether it waits for the charger, and whether it is a face repair. */
    internal data class Queued(val state: WorkInfo.State, val charging: Boolean, val again: Boolean = false)

    internal enum class Fix { NONE, REPLACE, AFTER, AGAIN }

    /**
     * What to do about a job's requests so they wait for the charger only when [charging]: nothing;
     * queue it again; queue again what waits behind a running request, after it; or, with a face
     * repair still waiting, queue the repair again (it waits for nothing) and the pass after it.
     */
    internal fun chargingFix(queued: List<Queued>, charging: Boolean): Fix {
        val waiting = queued.filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
        if (waiting.none { !it.again && it.charging != charging }) return Fix.NONE
        return when {
            queued.any { it.state == WorkInfo.State.RUNNING } -> Fix.AFTER
            waiting.any { it.again } -> Fix.AGAIN
            else -> Fix.REPLACE
        }
    }

    fun pause(context: Context) {
        WorkManager.getInstance(context).apply {
            cancelUniqueWork(SCAN_WORK)
            cancelUniqueWork(ANALYSIS_WORK)
            cancelUniqueWork(SMARTS_WORK)
            cancelUniqueWork(LookWorker.WORK)
        }
        context.getSharedPreferences("tasks", 0).edit().putBoolean("paused", true).apply()
    }

    fun paused(context: Context) = context.getSharedPreferences("tasks", 0).getBoolean("paused", false)

    fun clearPause(context: Context) {
        context.getSharedPreferences("tasks", 0).edit().putBoolean("paused", false).apply()
    }

    fun deepRequested(context: Context) =
        context.getSharedPreferences("tasks", 0).getBoolean("deep", false)

    fun setDeepRequested(context: Context, deep: Boolean) {
        context.getSharedPreferences("tasks", 0).edit().putBoolean("deep", deep).apply()
    }

    fun canNotify(context: Context) =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED

    private fun channels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(PROGRESS_CHANNEL, "Progress", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Photo reading and cleanup progress" }
        )
        manager.createNotificationChannel(
            NotificationChannel(DONE_CHANNEL, "Ready to review", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "When a deep cleanup is ready" }
        )
    }

    private fun openApp(context: Context, tab: String? = "cleanup"): PendingIntent =
        PendingIntent.getActivity(
            context,
            if (tab == null) 1 else 0,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("tab", tab),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    fun progress(context: Context, title: String, done: Int, total: Int, id: Int = PROGRESS_ID): ForegroundInfo {
        channels(context)
        val notification =
            NotificationCompat.Builder(context, PROGRESS_CHANNEL)
                .setSmallIcon(R.drawable.selects_mark)
                .setContentTitle(title)
                .setContentText(if (total > 0) ("%,d of %,d" + if (id == VIDEO_NOTIFICATION) "" else " photos").format(done, total) else null)
                .setProgress(total, done, total <= 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setContentIntent(openApp(context))
                .build()
        return if (Build.VERSION.SDK_INT >= 29)
            ForegroundInfo(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(id, notification)
    }

    fun done(context: Context, title: String, text: String, tab: String? = "cleanup") {
        if (!canNotify(context)) return
        channels(context)
        try {
            NotificationManagerCompat.from(context)
                .notify(
                    DONE_ID,
                    NotificationCompat.Builder(context, DONE_CHANNEL)
                        .setSmallIcon(R.drawable.selects_mark)
                        .setContentTitle(title)
                        .setContentText(text)
                        .setAutoCancel(true)
                        .setContentIntent(openApp(context, tab))
                        .build(),
                )
        } catch (_: SecurityException) {}
    }
}

/**
 * Runs as a foreground service with a progress notification when Android allows it, so long
 * work is not cut short. Otherwise the worker runs in bounded slices and retries.
 */
suspend fun CoroutineWorker.tryForeground(info: ForegroundInfo): Boolean =
    try {
        setForeground(info)
        true
    } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
    } catch (_: Exception) {
        false
    }
