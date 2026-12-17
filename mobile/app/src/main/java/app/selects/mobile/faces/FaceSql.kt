package app.selects.mobile.faces

import android.database.sqlite.SQLiteDatabase

/** The first column of every row of [sql]. */
internal fun SQLiteDatabase.longs(sql: String, args: Array<String>? = null): List<Long> =
    rawQuery(sql, args).use { c ->
        val list = ArrayList<Long>(c.count)
        while (c.moveToNext()) list += c.getLong(0)
        list
    }

/** [ids] as comma lists of up to 900, for `IN (...)`. */
internal inline fun inChunks(ids: Collection<Long>, block: (String) -> Unit) = ids.chunked(900).forEach { block(it.joinToString(",")) }

/** Whether [table] has a column called [column]. */
internal fun hasColumn(db: SQLiteDatabase, table: String, column: String): Boolean =
    db.rawQuery("PRAGMA table_info($table)", null).use { c -> generateSequence { if (c.moveToNext()) c.getString(1) else null }.any { it == column } }

/** Pairs the owner said are different people, smaller id first. */
internal fun notSamePairs(db: SQLiteDatabase): HashSet<Pair<Long, Long>> {
    val pairs = HashSet<Pair<Long, Long>>()
    db.rawQuery("SELECT a,b FROM not_same", null).use { c -> while (c.moveToNext()) pairs += c.getLong(0) to c.getLong(1) }
    return pairs
}
