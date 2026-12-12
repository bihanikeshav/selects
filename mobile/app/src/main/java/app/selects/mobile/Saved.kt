package app.selects.mobile

import android.content.Context

/** Everything Selects has freed, ever: kept on the phone, shown at the top of Clean up. */
object Saved {
    private fun prefs(context: Context) = context.getSharedPreferences("saved", Context.MODE_PRIVATE)

    fun bytes(context: Context): Long = prefs(context).getLong("bytes", 0)

    fun items(context: Context): Int = prefs(context).getInt("items", 0)

    @Synchronized
    fun add(context: Context, bytes: Long, items: Int) {
        if (bytes <= 0 && items <= 0) return
        val p = prefs(context)
        p.edit().putLong("bytes", p.getLong("bytes", 0) + bytes.coerceAtLeast(0)).putInt("items", p.getInt("items", 0) + items).apply()
    }
}
