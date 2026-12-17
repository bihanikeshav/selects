package app.selects.mobile.db

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import app.selects.mobile.gallery.MediaAccess
import app.selects.mobile.media.QualityAnalyzer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GalleryStoreMigrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setup() {
        context.deleteDatabase("selects.db")
    }

    @After
    fun cleanup() {
        context.deleteDatabase("selects.db")
    }

    /** The photos table exactly as schema version 5 shipped it, with one analysed, reviewed photo. */
    private fun createVersion5() {
        val file = context.getDatabasePath("selects.db").apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL(
                """CREATE TABLE photos (id INTEGER PRIMARY KEY, uri TEXT NOT NULL UNIQUE,
                name TEXT NOT NULL,status TEXT NOT NULL DEFAULT 'queued',preview TEXT,score INTEGER,
                reason TEXT,decision TEXT NOT NULL DEFAULT 'unreviewed',error TEXT,
                analysis_version INTEGER NOT NULL DEFAULT 0,
                taken INTEGER NOT NULL DEFAULT 0, album TEXT NOT NULL DEFAULT '',
                album_id TEXT NOT NULL DEFAULT '', bytes INTEGER NOT NULL DEFAULT 0,
                modified INTEGER NOT NULL DEFAULT 0, latitude REAL, longitude REAL,
                imported INTEGER NOT NULL DEFAULT 1, source TEXT NOT NULL DEFAULT 'picked',
                collection TEXT NOT NULL DEFAULT '', sha TEXT, visual_hash TEXT, visual TEXT,
                detail REAL, clipped REAL, aspect REAL NOT NULL DEFAULT 0,
                metadata_version INTEGER NOT NULL DEFAULT 0, present INTEGER NOT NULL DEFAULT 1,
                seen TEXT NOT NULL DEFAULT '', relative_path TEXT NOT NULL DEFAULT '')"""
            )
            db.execSQL("CREATE INDEX photos_status ON photos(status,id)")
            db.execSQL("CREATE INDEX photos_gallery ON photos(source,present,album_id)")
            db.execSQL(
                "CREATE TABLE jobs (key TEXT PRIMARY KEY,stage TEXT NOT NULL,done INTEGER NOT NULL,total INTEGER NOT NULL,status TEXT NOT NULL)"
            )
            db.execSQL("CREATE TABLE album_names (key TEXT PRIMARY KEY, name TEXT NOT NULL)")
            app.selects.mobile.ml.SmartsStore.createTable(db)
            db.insert(
                "photos",
                null,
                ContentValues().apply {
                    put("uri", "content://media/external/images/media/7")
                    put("name", "20260404_164714_001.jpg")
                    put("status", "ready")
                    put("score", 81)
                    put("decision", "keep")
                    put("analysis_version", QualityAnalyzer.VERSION)
                    put("taken", 1775301434642L)
                    put("source", "gallery")
                    put("bytes", 100)
                    put("modified", 1)
                    put("detail", 0.02)
                    put("metadata_version", 2)
                    put("relative_path", "DCIM/Camera/")
                },
            )
            db.version = 5
        }
    }

    @Test
    fun version5DataSurvivesAndBurstsAreBackfilledWithoutReanalysis() {
        createVersion5()
        PhotoStore(context).use { store ->
            val old = store.find("content://media/external/images/media/7")!!
            assertEquals("keep", old.decision)
            assertEquals("ready", old.status)
            assertEquals(81, old.score)
            assertEquals(2, old.metadataVersion)
            assertNull(old.burstId)
            assertFalse(old.burstBest)
            assertEquals(7, store.readableDatabase.version)

            // The next scan reads the SEF trailer only (the file is unchanged).
            val entry =
                MediaEntry(
                    old.uri,
                    old.name,
                    taken = old.taken,
                    bytes = 100,
                    modified = 1,
                    relativePath = "DCIM/Camera/",
                    metadataRead = true,
                    burstId = "1439714689",
                    burstBest = true,
                )
            store.upsertBatch(listOf(entry), "scan", MediaAccess.metadataVersion(true), store.scanSnapshot())
            val now = store.find(old.uri)!!
            assertEquals("1439714689", now.burstId)
            assertTrue(now.burstBest)
            assertEquals(4, now.metadataVersion)
            assertEquals("ready", now.status)
            assertEquals("keep", now.decision)
            assertEquals(0.02, now.detail!!, 0.0)

            // A scan that does not read the file keeps the burst; a changed file clears it.
            store.upsertBatch(listOf(entry.copy(metadataRead = false, burstId = null, burstBest = false)), "scan2", 4, store.scanSnapshot())
            assertEquals("1439714689", store.find(old.uri)!!.burstId)
            store.upsertBatch(listOf(entry.copy(modified = 2, metadataRead = false, burstId = null)), "scan3", 4, store.scanSnapshot())
            assertNull(store.find(old.uri)!!.burstId)
            assertFalse(store.find(old.uri)!!.burstBest)
        }
    }

    @Test
    fun freshInstallHasTheBurstColumns() {
        PhotoStore(context).use { store ->
            val id = store.upsert(MediaEntry("content://media/external/images/media/1", "a.jpg", metadataRead = true, burstId = "5", burstBest = true), "s")
            assertEquals("5", store.catalog().single { it.id == id }.burstId)
        }
    }
}
