package app.selects.mobile

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import java.util.concurrent.ThreadFactory

/** Background reading must never cost the owner a frame. */
object Gentle {
    /** Threads below everything that draws the screen. */
    fun threads(name: String) = ThreadFactory { task ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND + Process.THREAD_PRIORITY_LESS_FAVORABLE)
            task.run()
        }, name)
    }

    /** True while the app is on screen: background work then goes one photo at a time. */
    fun appVisible(@Suppress("UNUSED_PARAMETER") context: Context): Boolean {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        return info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    }

    const val PAUSE_MS = 60L
}
