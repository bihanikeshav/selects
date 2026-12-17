package app.selects.mobile

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.selects.mobile.work.Work
import app.selects.mobile.work.tryForeground
import app.selects.mobile.video.ShrinkTo
import app.selects.mobile.video.VideoCheck
import app.selects.mobile.video.Videos

/**
 * Debug builds only. Encodes one video with given settings into cache/probe/ for measuring on a
 * computer. Jobs are lines "tag id short bitrate fps30", separated by ';'.
 * adb shell am broadcast -a app.selects.mobile.PROBE -n app.selects.mobile/.ShrinkProbeReceiver --es jobs "..."
 */
class ShrinkProbeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val jobs = intent.getStringExtra("jobs") ?: return
        val request = OneTimeWorkRequestBuilder<ShrinkProbeWorker>().setInputData(workDataOf("jobs" to jobs)).build()
        WorkManager.getInstance(context).enqueueUniqueWork("probe", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        Log.i(TAG, "queued")
    }

    companion object {
        const val TAG = "SelectsProbe"
    }
}

class ShrinkProbeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // A foreground job, like the real shrink, or Android freezes the app mid-encode.
        tryForeground(Work.progress(applicationContext, "Measuring video copies", 0, 1, Work.VIDEO_NOTIFICATION))
        val dir = File(applicationContext.cacheDir, "probe").apply { mkdirs() }
        val all = withContext(Dispatchers.IO) { Videos.list(applicationContext) }.associateBy { it.id }
        for (line in inputData.getString("jobs").orEmpty().split(';').map { it.trim() }.filter { it.isNotEmpty() }) {
            val f = line.split(' ')
            val tag = f[0]
            val video = all[f[1].toLong()] ?: run { Log.w(ShrinkProbeReceiver.TAG, "$tag: no video ${f[1]}"); continue }
            val to = ShrinkTo(f[2].toInt(), f[3].toInt(), f[4] == "1")
            val out = File(dir, "$tag.mp4").apply { delete() }
            val start = System.currentTimeMillis()
            val ok = VideoShrinkWorker.export(applicationContext, video, out, null, to, if (to.bitrate > 0) to.bitrate else Videos.bitrate(video, to.copy(bitrate = ShrinkTo.ALL.first { it.shortSide == to.shortSide }.bitrate), VideoCheck.info(applicationContext, video.uri)?.fps ?: 30f), keepHdr10Plus = f.getOrNull(5) != "nohdr10plus")
            val ms = System.currentTimeMillis() - start
            val source = withContext(Dispatchers.IO) { VideoCheck.info(applicationContext, video.uri) }
            val check = if (ok && source != null) VideoCheck.check(source, out, to) else null
            Log.i(ShrinkProbeReceiver.TAG, "PROBE $tag ok=$ok ms=$ms bytes=${out.length()} check=${check?.ok} why=${check?.why}")
        }
        Log.i(ShrinkProbeReceiver.TAG, "PROBE done")
        return Result.success()
    }
}
