package app.selects.mobile

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Why the app last died, for Models & health: Android's own record of it, and the error when it was
 * one of ours. Nothing leaves the phone.
 */
object LastCrash {
    private val format = DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.ENGLISH)
    @Volatile private var watching = false

    /** One ending Android noted. [ourError]: an error in the app's own code, which [note] has too. */
    private class Exit(val at: Long, val text: String, val ourError: Boolean)

    private fun prefs(context: Context) = context.getSharedPreferences("last_crash", Context.MODE_PRIVATE)

    /** Notes an error nobody caught on its way to ending the app. */
    @Synchronized
    fun watch(context: Context) {
        if (watching) return
        watching = true
        val app = context.applicationContext
        val next = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { note(app, error, System.currentTimeMillis()) }
            next?.uncaughtException(thread, error)
        }
    }

    internal fun note(context: Context, error: Throwable, now: Long) {
        // The app is about to be gone: written before returning.
        prefs(context).edit().putLong("at", now).putString("what", describe(error)).commit()
    }

    /** The deepest cause, and the first line of the app's own code it came through. */
    internal fun describe(error: Throwable): String {
        val causes = generateSequence(error) { it.cause }.take(8).toList()
        val root = causes.last()
        val ours = causes.asReversed().firstNotNullOfOrNull { e -> e.stackTrace.firstOrNull { it.className.startsWith("app.selects") } }
        return listOfNotNull(root.javaClass.simpleName, root.message?.take(160), ours?.let { "${it.fileName}:${it.lineNumber}" }).joinToString(", ")
    }

    /** "12 Dec, 14:30: Ran out of memory", or null when the app never died on its own. */
    fun line(context: Context): String? {
        val noted = prefs(context).getLong("at", 0)
        val what = prefs(context).getString("what", null)
        val system = if (Build.VERSION.SDK_INT >= 30) runCatching { system(context) }.getOrNull() else null
        // When both are of the same crash, ours says more; otherwise the newer one counts.
        val ours = what != null && (system == null || noted > system.at || (system.ourError && system.at - noted < 10_000))
        val (at, text) = if (ours) noted to what else (system ?: return null).let { it.at to it.text }
        return "${Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(format)}: $text"
    }

    @androidx.annotation.RequiresApi(30)
    private fun system(context: Context): Exit? =
        context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 10).firstNotNullOfOrNull { e ->
            val why =
                when (e.reason) {
                    ApplicationExitInfo.REASON_CRASH -> "The app hit an error"
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "A chip driver or video decoder crashed"
                    ApplicationExitInfo.REASON_ANR -> "The app stopped responding"
                    // In the background this is ordinary: Android makes room for other apps.
                    ApplicationExitInfo.REASON_LOW_MEMORY -> if (e.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) "The phone ran out of memory" else null
                    else -> null
                }
            why?.let { Exit(e.timestamp, listOfNotNull(it, e.description?.take(160), if (e.rss > 0) "${e.rss / 1024} MB in use" else null).joinToString(", "), e.reason == ApplicationExitInfo.REASON_CRASH) }
        }
}
