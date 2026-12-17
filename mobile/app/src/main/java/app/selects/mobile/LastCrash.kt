package app.selects.mobile

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Why the app died, for Models & health and the crash log: Android's own record of each ending, and
 * the full error when it was one of ours. Nothing leaves the phone unless the owner copies it.
 */
object LastCrash {
    private val format = DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.ENGLISH)
    private const val KEEP = 20
    @Volatile private var watching = false

    /** One ending Android noted. [ourError]: an error in the app's own code, which [note] has too. */
    private class Exit(val at: Long, val text: String, val ourError: Boolean)

    /** One line of the crash log. [trace]: the error's stack, or Android's report of a hang. */
    data class Entry(val at: Long, val title: String, val detail: String, val trace: String?)

    private fun prefs(context: Context) = context.getSharedPreferences("last_crash", Context.MODE_PRIVATE)

    /** Notes an error nobody caught on its way to ending the app. Set when the process starts. */
    @Synchronized
    fun watch(context: Context) {
        if (watching) return
        watching = true
        val app = context.applicationContext
        val next = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { note(app, error, System.currentTimeMillis(), thread.name) }
            next?.uncaughtException(thread, error)
        }
    }

    internal fun note(context: Context, error: Throwable, now: Long, thread: String = "main") {
        val prefs = prefs(context)
        val kept = runCatching { JSONArray(prefs.getString("errors", "[]")) }.getOrDefault(JSONArray())
        val record = JSONObject().put("at", now).put("what", describe(error)).put("thread", thread).put("trace", error.stackTraceToString().take(12_000))
        val list = (0 until kept.length()).map { kept.getJSONObject(it) }.takeLast(KEEP - 1) + record
        // The app is about to be gone: written before returning.
        prefs.edit().putLong("at", now).putString("what", describe(error)).putString("errors", JSONArray(list).toString()).commit()
    }

    /** The deepest cause, and the first line of the app's own code it came through. */
    internal fun describe(error: Throwable): String {
        val causes = generateSequence(error) { it.cause }.take(8).toList()
        val root = causes.last()
        val ours = causes.asReversed().firstNotNullOfOrNull { e -> e.stackTrace.firstOrNull { it.className.startsWith("app.selects") } }
        return listOfNotNull(root.javaClass.simpleName, root.message?.take(160), ours?.let { "${it.fileName}:${it.lineNumber}" }).joinToString(", ")
    }

    fun time(at: Long): String = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(format)

    /** "12 Dec, 14:30: Ran out of memory", or null when the app never died on its own. */
    fun line(context: Context): String? {
        val noted = prefs(context).getLong("at", 0)
        val what = prefs(context).getString("what", null)
        val system = if (Build.VERSION.SDK_INT >= 30) runCatching { system(context) }.getOrNull() else null
        // When both are of the same crash, ours says more; otherwise the newer one counts.
        val ours = what != null && (system == null || noted > system.at || (system.ourError && system.at - noted < 10_000))
        val (at, text) = if (ours) noted to what else (system ?: return null).let { it.at to it.text }
        return "${time(at)}: $text"
    }

    /** Every ending on record, newest first: Android's list joined with the errors noted here. */
    fun entries(context: Context): List<Entry> {
        val ours = errors(context)
        val system = if (Build.VERSION.SDK_INT >= 30) runCatching { systemEntries(context) }.getOrDefault(emptyList()) else emptyList()
        return merge(ours, system)
    }

    /** The errors [note] kept, oldest first. */
    internal fun errors(context: Context): List<Entry> {
        val kept = runCatching { JSONArray(prefs(context).getString("errors", "[]")) }.getOrDefault(JSONArray())
        return (0 until kept.length()).map { i ->
            val o = kept.getJSONObject(i)
            Entry(o.getLong("at"), "Error in the app", listOf(o.optString("what"), "thread ${o.optString("thread")}").filter { it.isNotBlank() }.joinToString(", "), o.optString("trace").ifBlank { null })
        }
    }

    /** An error of ours and Android's record of the same crash become one entry, with our stack. */
    internal fun merge(ours: List<Entry>, system: List<Pair<Entry, Boolean>>): List<Entry> {
        // Closest pairs first, so two crashes close together each get their own stack.
        val pairs =
            system.indices.filter { system[it].second }
                .flatMap { s -> ours.indices.map { o -> Triple(s, o, kotlin.math.abs(system[s].first.at - ours[o].at)) } }
                .filter { it.third < 10_000 }
                .sortedBy { it.third }
        val matchOf = HashMap<Int, Int>()
        val used = HashSet<Int>()
        for ((s, o, _) in pairs) if (s !in matchOf && o !in used) { matchOf[s] = o; used += o }
        val joined =
            system.mapIndexed { s, (entry, _) ->
                val match = matchOf[s]
                if (match == null) entry
                else {
                    used += match
                    entry.copy(detail = listOf(ours[match].detail, entry.detail).filter { it.isNotBlank() }.joinToString(", "), trace = ours[match].trace)
                }
            }
        return (joined + ours.filterIndexed { i, _ -> i !in used }).sortedByDescending { it.at }
    }

    /** All of it as text, to paste into a message. */
    fun text(entries: List<Entry>): String =
        entries.joinToString("\n\n") { e -> listOfNotNull("${time(e.at)}  ${e.title}", e.detail.ifBlank { null }, e.trace).joinToString("\n") }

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

    /** Android's record of each time the app ended other than by the owner, with whether it was our error. */
    @androidx.annotation.RequiresApi(30)
    private fun systemEntries(context: Context): List<Pair<Entry, Boolean>> =
        context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 0).mapNotNull { e ->
            val title =
                when (e.reason) {
                    ApplicationExitInfo.REASON_CRASH -> "Error in the app"
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "Crash in a driver or decoder"
                    ApplicationExitInfo.REASON_ANR -> "Stopped responding"
                    ApplicationExitInfo.REASON_LOW_MEMORY -> "Closed for memory"
                    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Closed for using too much power"
                    ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "Could not start"
                    ApplicationExitInfo.REASON_SIGNALED -> "Stopped by the phone"
                    else -> return@mapNotNull null
                }
            val seen = if (e.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) "on screen" else "in the background"
            val detail = listOfNotNull(seen, e.description?.take(160), if (e.rss > 0) "${e.rss / 1024} MB in use" else null, e.processName.takeIf { it != context.packageName }).joinToString(", ")
            // A hang comes with Android's report of every thread; a native crash's report is binary from Android 12.
            val trace = if (e.reason == ApplicationExitInfo.REASON_ANR || (e.reason == ApplicationExitInfo.REASON_CRASH_NATIVE && Build.VERSION.SDK_INT < 31)) runCatching { e.traceInputStream?.bufferedReader()?.use { it.readText().take(24_000) } }.getOrNull() else null
            Entry(e.timestamp, title, detail, trace) to (e.reason == ApplicationExitInfo.REASON_CRASH)
        }
}
