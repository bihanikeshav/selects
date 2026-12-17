package app.selects.mobile.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.Closeable

/**
 * One of the app's databases. Opened by many short-lived instances, so opening goes one at a time:
 * two that both found no tables would both create them, and the second would crash the first launch.
 */
abstract class Store(context: Context, name: String, version: Int) : SQLiteOpenHelper(context, name, null, version), Closeable {
    override fun getWritableDatabase(): SQLiteDatabase = synchronized(Opening) { super.getWritableDatabase() }

    override fun getReadableDatabase(): SQLiteDatabase = synchronized(Opening) { super.getReadableDatabase() }

    private companion object Opening
}
