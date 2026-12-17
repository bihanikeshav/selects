package app.selects.mobile

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import org.junit.Test
import org.junit.runner.RunWith
import app.selects.mobile.work.SMARTS_WORK
import app.selects.mobile.work.Work

/**
 * Starts the real model pass (SmartsWorker through WorkManager) and lets it run for a while, for
 * on-device timing without touching the UI. Timings go to logcat (tag SelectsSmarts).
 *
 *   adb shell am instrument -w -e class app.selects.mobile.SmartsRun -e minutes 3 \
 *     app.selects.mobile.test/androidx.test.runner.AndroidJUnitRunner
 *
 * The pass is cancelled at the end (rows already saved stay); the app restarts it on its own.
 */
@RunWith(AndroidJUnit4::class)
class SmartsRun {
    @Test
    fun readPhotos() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val minutes = InstrumentationRegistry.getArguments().getString("minutes")?.toLongOrNull() ?: 3
        val work = WorkManager.getInstance(context)
        Work.smarts(context)
        val end = System.currentTimeMillis() + minutes * 60_000
        while (System.currentTimeMillis() < end) {
            val infos = work.getWorkInfosForUniqueWork(SMARTS_WORK).get()
            Log.i("SelectsSmarts", "run: " + infos.joinToString { it.state.name })
            if (infos.isNotEmpty() && infos.all { it.state.isFinished }) break
            Thread.sleep(5_000)
        }
        work.cancelUniqueWork(SMARTS_WORK).result.get()
    }
}
