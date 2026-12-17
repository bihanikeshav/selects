package app.selects.mobile.faces

import android.database.sqlite.SQLiteDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FaceSqlTest {
    private lateinit var db: SQLiteDatabase

    @Before
    fun setup() {
        db = SQLiteDatabase.create(null)
        db.execSQL("CREATE TABLE t (id INTEGER, name TEXT)")
        db.execSQL("CREATE TABLE not_same (a INTEGER NOT NULL,b INTEGER NOT NULL,PRIMARY KEY(a,b))")
    }

    @After
    fun cleanup() = db.close()

    @Test
    fun longsReadsTheFirstColumnInOrder() {
        listOf(3L, 1L, 2L).forEach { db.execSQL("INSERT INTO t(id,name) VALUES(?,?)", arrayOf<Any>(it, "x$it")) }
        assertEquals(listOf(1L, 2L, 3L), db.longs("SELECT id FROM t ORDER BY id"))
        assertEquals(listOf(2L), db.longs("SELECT id FROM t WHERE name=?", arrayOf("x2")))
        assertEquals(emptyList<Long>(), db.longs("SELECT id FROM t WHERE id>9"))
    }

    @Test
    fun chunksHoldAtMostNineHundredIds() {
        val lists = ArrayList<String>()
        inChunks((1L..1801L).toList()) { lists += it }
        assertEquals(3, lists.size)
        assertEquals((1L..900L).joinToString(","), lists[0])
        assertEquals("1801", lists[2])
        inChunks(emptyList()) { lists += it }
        assertEquals(3, lists.size)
    }

    @Test
    fun columnsAreFoundByName() {
        assertTrue(hasColumn(db, "t", "name"))
        assertFalse(hasColumn(db, "t", "kind"))
    }

    @Test
    fun notSamePairsAreRead() {
        db.execSQL("INSERT INTO not_same(a,b) VALUES(1,4),(2,3)")
        assertEquals(setOf(1L to 4L, 2L to 3L), notSamePairs(db))
    }
}
