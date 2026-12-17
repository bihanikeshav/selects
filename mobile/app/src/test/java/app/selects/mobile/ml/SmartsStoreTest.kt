package app.selects.mobile.ml

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.selects.mobile.db.MediaEntry
import app.selects.mobile.db.PhotoStore
import app.selects.mobile.media.Quality
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SmartsStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var photos: PhotoStore
    private lateinit var smarts: SmartsStore

    @Before
    fun setup() {
        context.deleteDatabase("selects.db")
        photos = PhotoStore(context)
        smarts = SmartsStore(photos)
    }

    @After
    fun cleanup() = photos.close()

    private fun entry(id: Int, taken: Long = id.toLong(), album: String = "camera", modified: Long = 1) =
        MediaEntry("content://media/external/images/media/$id", "$id.jpg", taken = taken, albumId = album, bytes = 100, modified = modified)

    /** A gallery photo whose analysis finished. */
    private fun ready(id: Int, taken: Long = id.toLong(), album: String = "camera"): Long {
        val photo = photos.upsert(entry(id, taken, album), "scan")
        photos.queueAnalysis(listOf(photo))
        photos.complete(photo, null, Quality(80, .01, 0.0))
        return photo
    }

    private fun embedding(seed: Int) = SmartsStore.unit(FloatArray(768) { ((it * 31 + seed * 17) % 97 - 48).toFloat() })

    private fun smart(seed: Int, tags: Map<String, Float> = mapOf("people" to 0.9f, "landscape" to 0.1f)) =
        Smart(0.5f + seed / 100f, 5f + seed / 10f, embedding(seed), tags)

    @Test
    fun savesAndLoadsRows() {
        val a = ready(1)
        val b = ready(2)
        smarts.save(listOf(SmartRow(a, smart(1), "k"), SmartRow(b, Smart(null, 4.2f, null, emptyMap()), null)))
        val loaded = smarts.load(listOf(a, b, 999L))
        assertEquals(setOf(a, b), loaded.keys)
        val first = loaded.getValue(a)
        assertEquals(0.51f, first.quality!!, 0f)
        assertEquals(5.1f, first.aesthetic!!, 1e-6f)
        assertEquals(mapOf("people" to 0.9f, "landscape" to 0.1f), first.tags)
        val expected = embedding(1)
        var cos = 0f
        for (i in 0 until 768) cos += first.embedding!![i] * expected[i]
        assertTrue(cos > 0.9999f)
        val second = loaded.getValue(b)
        assertNull(second.quality)
        assertNull(second.embedding)
        assertNull(second.tag("people"))
        assertEquals(0.9f, first.tag("people")!!, 0f)
        assertEquals(0f, first.tag("food")!!, 0f)
        assertTrue(first.has("people"))
        assertFalse(first.has("landscape"))
    }

    @Test
    fun loadsThousandsOfIdsAcrossChunks() {
        val ids = (1..2500).map { ready(it) }
        smarts.save(ids.map { SmartRow(it, Smart(0.5f, 5f, null, emptyMap()), null) })
        assertEquals(2500, smarts.load(ids).size)
    }

    @Test
    fun missingIsNewestFirstInTrackedFoldersAndSkipsDoneRows() {
        val old = ready(1, taken = 10)
        val new = ready(2, taken = 30)
        val mid = ready(3, taken = 20)
        ready(4, taken = 40, album = "whatsapp")
        photos.upsert(entry(5, taken = 50), "scan") // Not analysed yet.
        assertEquals(listOf(new, mid, old), smarts.missing(10, folders = setOf("camera")).map { it.id })
        assertEquals(listOf(old, new), smarts.missing(2, priorityIds = listOf(old), folders = setOf("camera")).map { it.id })
        assertEquals(4, smarts.missingCount())
        assertEquals(0, smarts.missingCount(folders = emptySet()))
        smarts.save(listOf(SmartRow(new, smart(2), "k")))
        assertEquals(listOf(mid, old), smarts.missing(10, folders = setOf("camera")).map { it.id })
    }

    @Test
    fun rowsMissingAFieldAreRedoneOnlyWhenThatModelIsAvailable() {
        val a = ready(1)
        val b = ready(2)
        smarts.save(listOf(SmartRow(a, Smart(null, 5f, embedding(1), emptyMap()), null)))
        smarts.save(listOf(SmartRow(b, Smart(null, null, null, emptyMap()), null, failed = true)))
        assertEquals(emptyList<Long>(), smarts.missing(10, needs = SmartNeeds(false, true, true)).map { it.id })
        // Quality is available now: the photo without it is read again; the unreadable one is not.
        assertEquals(listOf(a), smarts.missing(10, needs = SmartNeeds(true, true, true)).map { it.id })
    }

    @Test
    fun changedFileDropsItsRow() {
        val a = ready(1)
        smarts.save(listOf(SmartRow(a, smart(1), "k")))
        photos.upsertBatch(listOf(entry(1, modified = 2)), "scan2", 1, photos.scanSnapshot())
        assertTrue(smarts.load(listOf(a)).isEmpty())
    }

    @Test
    fun retagFindsRowsWithOtherPromptsAndSavesNewTags() {
        val a = ready(1)
        val b = ready(2)
        smarts.save(listOf(SmartRow(a, smart(1), "old"), SmartRow(b, smart(2), "new")))
        assertEquals(listOf(a), smarts.retagCandidates("new", 10).map { it.first })
        smarts.saveTags(mapOf(a to mapOf("document" to 0.97f)), "new")
        assertEquals(mapOf("document" to 0.97f), smarts.load(listOf(a)).getValue(a).tags)
        assertTrue(smarts.retagCandidates("new", 10).isEmpty())
    }

    @Test
    fun upgradeFromVersion4KeepsPhotosAndAddsTheTable() {
        val a = ready(1)
        photos.decide(a, "keep")
        photos.writableDatabase.execSQL("DROP TABLE smarts")
        photos.writableDatabase.version = 4
        photos.close()
        photos = PhotoStore(context)
        smarts = SmartsStore(photos)
        assertEquals("keep", photos.catalog().single().decision)
        assertEquals(0, smarts.count())
        smarts.save(listOf(SmartRow(a, smart(1), "k")))
        assertEquals(1, smarts.count())
        assertEquals(7, photos.readableDatabase.version)
    }

    @Test
    fun signalsMapTagsToFaces() {
        val people = Smarts.signal(smart(1, mapOf("people" to 0.9f, "group" to 0.1f)))
        assertEquals(1, people.faces)
        assertEquals(0.51f, people.quality!!, 0f)
        assertEquals(2, Smarts.signal(smart(1, mapOf("people" to 0.9f, "group" to 0.8f))).faces)
        assertEquals(0, Smarts.signal(smart(1, mapOf("people" to 0.1f, "landscape" to 0.9f))).faces)
        assertNull(Smarts.signal(smart(1, emptyMap())).faces)
        assertNull(people.hasMe)
        assertEquals(mapOf(7L to mapOf("people" to 0.9f)), Smarts.tags(mapOf(7L to smart(1, mapOf("people" to 0.9f)), 8L to smart(2, emptyMap()))))
    }
}
