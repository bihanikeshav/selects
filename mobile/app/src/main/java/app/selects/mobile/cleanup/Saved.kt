package app.selects.mobile.cleanup

import android.content.Context
import android.content.SharedPreferences
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import app.selects.mobile.video.Replacements

/**
 * Everything Selects has freed, ever: kept on the phone, shown on the totals page. An original
 * that left a smaller copy behind counts for the difference, and what is restored is taken off again.
 */
object Saved {
    /** Where the space came from. The names are stored: do not rename. */
    enum class Kind { CLEARED, VIDEO, CUT, PHOTO, RAW }

    /** One item that left: its MediaStore address and the space it freed. */
    data class Entry(val uri: String, val kind: Kind, val bytes: Long)

    data class Part(val bytes: Long = 0, val items: Int = 0)

    data class Totals(
        val bytes: Long = 0,
        val items: Int = 0,
        val thisMonth: Long = 0,
        val parts: Map<Kind, Part> = emptyMap(),
        /** From before the app noted where space came from. */
        val earlier: Part = Part(),
        /** Google Photos batches: photos and videos kept, and removed from the phone again. */
        val googleKept: Int = 0,
        val googleRemoved: Int = 0,
    )

    private const val LOG = "log"

    private fun prefs(context: Context) = context.getSharedPreferences("saved", Context.MODE_PRIVATE)

    private fun month(at: Long) = "month." + YearMonth.from(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))

    fun kindOf(r: Replacements.Done): Kind =
        when (r.kind) {
            Replacements.CUT -> Kind.CUT
            Replacements.RAW -> Kind.RAW
            Replacements.PHOTO -> Kind.PHOTO
            else -> Kind.VIDEO
        }

    /** What clearing this original frees: its size, less the copy that stays. */
    fun freedBy(r: Replacements.Done): Long = if (r.originalBytes > 0 && r.copyBytes > 0) (r.originalBytes - r.copyBytes).coerceAtLeast(0) else r.saved.coerceAtLeast(0)

    @Synchronized
    fun add(context: Context, entries: List<Entry>, now: Long = System.currentTimeMillis()) {
        if (entries.isEmpty()) return
        val p = prefs(context)
        val edit = p.edit()
        edit.change("bytes", "items", p, entries.sumOf { it.bytes }, entries.size)
        entries.groupBy { it.kind }.forEach { (kind, some) -> edit.change("${kind.name}.bytes", "${kind.name}.items", p, some.sumOf { it.bytes }, some.size) }
        edit.putLong(month(now), p.getLong(month(now), 0) + entries.sumOf { it.bytes })
        // What each one counted for, for as long as it can still be restored.
        val lines = entries.mapNotNull { e -> ClearedLog.key(e.uri)?.let { "$it|${e.kind.name}|${e.bytes}|$now" } }
        val keys = lines.mapTo(HashSet()) { it.substringBefore('|') }
        edit.putStringSet(LOG, ClearedLog.prune(p.getStringSet(LOG, emptySet()).orEmpty(), now).filter { it.substringBefore('|') !in keys }.toSet() + lines).apply()
    }

    /** These are back in the gallery. One cleared before the app noted its details counts for its size. */
    @Synchronized
    fun restored(context: Context, items: List<ClearedItem>) {
        if (items.isEmpty()) return
        val p = prefs(context)
        val log = p.getStringSet(LOG, emptySet()).orEmpty().associateBy { it.substringBefore('|') }
        val edit = p.edit()
        val noted = items.mapNotNull { ClearedLog.key(it.uri) }.mapNotNull { log[it] }.map { it.split('|') }
        val unknown = items.filter { ClearedLog.key(it.uri) !in log }
        edit.change("bytes", "items", p, -noted.sumOf { it[2].toLong() } - unknown.sumOf { it.bytes }, -items.size)
        noted.groupBy { it[1] }.forEach { (kind, some) -> edit.change("$kind.bytes", "$kind.items", p, -some.sumOf { it[2].toLong() }, -some.size) }
        noted.groupBy { month(it[3].toLong()) }.forEach { (key, some) -> edit.putLong(key, (p.getLong(key, 0) - some.sumOf { it[2].toLong() }).coerceAtLeast(0)) }
        val back = noted.mapTo(HashSet()) { it[0] }
        edit.putStringSet(LOG, log.filterKeys { it !in back }.values.toSet()).apply()
    }

    @Synchronized
    fun google(context: Context, kept: Int = 0, removed: Int = 0) {
        val p = prefs(context)
        p.edit().putInt("google.kept", p.getInt("google.kept", 0) + kept).putInt("google.removed", p.getInt("google.removed", 0) + removed).apply()
    }

    fun totals(context: Context, now: Long = System.currentTimeMillis()): Totals {
        val p = prefs(context)
        val parts = Kind.entries.associateWith { Part(p.getLong("${it.name}.bytes", 0), p.getInt("${it.name}.items", 0)) }.filterValues { it.items > 0 }
        val bytes = p.getLong("bytes", 0)
        val items = p.getInt("items", 0)
        return Totals(
            bytes, items, p.getLong(month(now), 0), parts,
            Part((bytes - parts.values.sumOf { it.bytes }).coerceAtLeast(0), (items - parts.values.sumOf { it.items }).coerceAtLeast(0)),
            p.getInt("google.kept", 0), p.getInt("google.removed", 0),
        )
    }

    private fun SharedPreferences.Editor.change(bytes: String, items: String, now: SharedPreferences, by: Long, count: Int) {
        putLong(bytes, (now.getLong(bytes, 0) + by).coerceAtLeast(0))
        putInt(items, (now.getInt(items, 0) + count).coerceAtLeast(0))
    }
}
