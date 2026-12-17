package app.selects.mobile.cleanup

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import app.selects.mobile.db.Photo

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CleanupCacheTest {
    private fun photo(id: Long) = Photo(id, "content://media/external/images/media/$id", "p$id.jpg", "ready", null, null, null, "unreviewed", null, bytes = 1000 * id)

    @Test
    fun savedResultsComeBackWithoutPhotosThatAreGone() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val photos = (1L..6L).map(::photo)
        val albums = listOf(CleanupGroup(Cleanup.SIMILAR, photos[0], listOf(photos[1], photos[2])), CleanupGroup(Cleanup.SCREENSHOTS, null, listOf(photos[3])))
        CleanupCache.write(context, CleanupCache.Saved(albums, emptyList()))
        val back = CleanupCache.read(context, photos.filter { it.id != 3L })!!
        assertEquals(listOf(listOf(2L)), back.albums.filter { it.kind == Cleanup.SIMILAR }.map { g -> g.candidates.map { it.id } })
        assertEquals(1L, back.albums.first().keeper!!.id)
        assertTrue(back.deep.isEmpty())
    }

    @Test
    fun opensFromAReadOfJustThePhotosInIt() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val p = (1L..40L).map(::photo)
        val story = CleanupGroup("story", null, listOf(p[6]), repeats = mapOf(7L to p[8]))
        CleanupCache.write(context, CleanupCache.Saved(listOf(CleanupGroup(Cleanup.SIMILAR, p[0], listOf(p[1]))), emptyList(), listOf(story), listOf(p[10]), listOf(p[11]), listOf(p[12])))
        var asked = emptyList<Long>()
        val back = CleanupCache.load(context) { ids -> asked = ids; p.filter { it.id in ids } }!!
        assertEquals(setOf(1L, 2L, 7L, 9L, 11L, 12L, 13L), asked.toSet())
        assertEquals("a trip's extra takes know what they repeat", 9L, back.story.single().repeats.getValue(7L).id)
        assertEquals(listOf(11L, 12L, 13L), (back.rawCopies + back.oldRaws + back.protectedPhotos).map { it.id })
    }

    @Test
    fun clearedPhotosLeaveTheirGroup() {
        val p = (1L..4L).map(::photo)
        val groups = listOf(CleanupGroup(Cleanup.SIMILAR, p[0], listOf(p[1], p[2])), CleanupGroup(Cleanup.SCREENSHOTS, null, listOf(p[3])))
        val left = CleanupCache.drop(groups, setOf(2L, 3L, 4L))
        assertTrue(left.isEmpty())
        // The kept photo itself went: the next one is kept instead.
        val promoted = CleanupCache.drop(groups, setOf(1L))
        assertEquals(2L, promoted.first { it.kind == Cleanup.SIMILAR }.keeper!!.id)
        assertEquals(listOf(3L), promoted.first { it.kind == Cleanup.SIMILAR }.candidates.map { it.id })
        assertNull(CleanupCache.drop(listOf(CleanupGroup(Cleanup.SIMILAR, p[0], listOf(p[1]))), setOf(1L)).firstOrNull())
    }
}
