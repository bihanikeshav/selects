package app.selects.mobile.work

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
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import app.selects.mobile.AnalysisWorker
import app.selects.mobile.AppSettings
import app.selects.mobile.GalleryScanWorker
import app.selects.mobile.LookWorker
import app.selects.mobile.MainActivity
import app.selects.mobile.R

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
     * read finishes at once. Waits for the charger when the person asked for that.
     */
    fun smarts(context: Context) {
        if (paused(context)) return
        WorkManager.getInstance(context)
            .enqueueUniqueWork(
                SMARTS_WORK,
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<app.selects.mobile.ml.SmartsWorker>()
                    .setConstraints(chargingConstraints(context))
                    .build(),
            )
    }

    /**
     * A queued job keeps the charger rule it was queued with. When "Only work while charging" changes,
     * and when the app opens, jobs waiting under the other rule are queued again with this one.
     * A job that is running is left alone: it does all there is to do.
     */
    fun matchCharging(context: Context) {
        val appContext = context.applicationContext
        Thread {
            runCatching {
                val manager = WorkManager.getInstance(appContext)
                val charging = AppSettings.chargingOnly(appContext)
                val jobs = listOf<Pair<String, () -> Unit>>(
                    SMARTS_WORK to { smarts(appContext) },
                    LookWorker.WORK to { LookWorker.start(appContext) },
                    app.selects.mobile.faces.Faces.WORK to { app.selects.mobile.faces.Faces.start(appContext) },
                )
                for ((name, start) in jobs) {
                    val infos = manager.getWorkInfosForUniqueWork(name).get()
                    val waiting = infos.filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
                    if (infos.any { it.state == WorkInfo.State.RUNNING } || waiting.none { it.constraints.requiresCharging() != charging }) continue
                    manager.cancelUniqueWork(name).result.get()
                    start()
                }
            }
        }.start()
    }

    /** On the charger only, when the owner asked for that. */
    fun chargingConstraints(context: Context): Constraints =
        Constraints.Builder().setRequiresCharging(AppSettings.chargingOnly(context)).build()

    fun pause(context: Context) {
        WorkManager.getInstance(context).apply {
            cancelUniqueWork(SCAN_WORK)
            cancelUniqueWork(ANALYSIS_WORK)
            cancelUniqueWork(SMARTS_WORK)
            cancelUniqueWork(LookWorker.WORK)
        }
        prefs(context).edit().putBoolean("paused", true).apply()
    }

    fun paused(context: Context) = prefs(context).getBoolean("paused", false)

    fun clearPause(context: Context) {
        prefs(context).edit().putBoolean("paused", false).apply()
    }

    fun deepRequested(context: Context) =
        prefs(context).getBoolean("deep", false)

    fun setDeepRequested(context: Context, deep: Boolean) {
        prefs(context).edit().putBoolean("deep", deep).apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences("tasks", 0)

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
