package app.selects.mobile.video

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** An original that comes back from the trash is listed beside its smaller copy again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RestoredOriginalsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val film = "content://media/external/video/media/7"
    private val picture = "content://media/external/images/media/7"
    private val copy = "content://media/external/video/media/8"

    private fun record() {
        Replacements.record(context, 7, film, Uri.parse(copy), 900, Replacements.CUT, originalBytes = 1000, copyBytes = 100, fromMs = 5, toMs = 9, durationMs = 60)
        Replacements.record(context, 3, picture, Uri.parse("content://media/external/images/media/9"), 400, Replacements.PHOTO, originalBytes = 500, copyBytes = 100)
    }

    private fun back(there: Map<String, Long>, row: Long? = 3) = Replacements.bringBack(context, { there }, { row })

    @Test
    fun aRestoredOriginalIsListedAgainAsItWas() {
        record()
        val before = Replacements.all(context).associateBy { it.key }
        Replacements.setAside(context, before.values)
        assertTrue(Replacements.all(context).isEmpty())
        back(emptyMap())
        assertTrue("still in the trash", Replacements.all(context).isEmpty())
        back(mapOf(film to 1000L))
        assertEquals(listOf(before["7"]), Replacements.all(context))
        // The photo was given a new row while it was away.
        back(mapOf(picture to 500L), row = 40)
        assertEquals(before["p3"]!!.copy(original = 40), Replacements.all(context).single { !it.isVideo })
        assertEquals(2, Replacements.all(context).size)
    }

    @Test
    fun aPhotoNotReadYetWaits() {
        record()
        Replacements.setAside(context, Replacements.all(context).filter { !it.isVideo })
        back(mapOf(picture to 500L), row = null)
        assertEquals(1, Replacements.all(context).size)
        back(mapOf(picture to 500L))
        assertEquals(2, Replacements.all(context).size)
    }

    @Test
    fun anotherFileOrAnOldLinkIsNotListed() {
        record()
        Replacements.setAside(context, Replacements.all(context).filter { it.isVideo }, now = 0)
        back(mapOf(film to 999L))
        assertEquals("another size", 1, Replacements.all(context).size)
        // The next one set aside, much later, drops links no trash can hold any more.
        Replacements.setAside(context, Replacements.all(context), now = 50 * 86_400_000L)
        back(mapOf(film to 1000L))
        assertTrue(Replacements.all(context).isEmpty())
    }

    private fun video(id: Long, name: String, bytes: Long, length: Long = 60_000, taken: Long = 5_000_000) =
        Video(id, "content://media/external/video/media/$id", name, bytes, length, 3840, 2160, taken, "Camera", "DCIM/Camera/")

    @Test
    fun oldLinksAreFoundOnlyWhenCertain() {
        val original = video(1, "VID_1.mp4", 1000)
        val small = video(2, "VID_1 720p.mp4", 100)
        val found = Replacements.copyOf(original, listOf(original, small, video(3, "VID_10 720p.mp4", 100)))!!
        assertEquals(small.uri to Replacements.VIDEO, found.copy to found.kind)
        assertEquals(1000L to 100L, found.originalBytes to found.copyBytes)
        assertEquals(Replacements.CUT, Replacements.copyOf(original, listOf(video(2, "VID_1 cut (1).mp4", 100, length = 20_000)))!!.kind)
        assertNull("two fit", Replacements.copyOf(original, listOf(small, small.copy(id = 4, name = "VID_1 1080p.mp4"))))
        assertNull("another length", Replacements.copyOf(original, listOf(small.copy(durationMs = 30_000))))
        assertEquals("same folder", small.uri, Replacements.copyOf(original, listOf(small.copy(taken = 9_000_000)))!!.copy)
        assertNull("another folder and day", Replacements.copyOf(original, listOf(small.copy(taken = 9_000_000, relativePath = "Movies/Selects/"))))
        assertNull("larger", Replacements.copyOf(original, listOf(small.copy(bytes = 2000))))
        assertNull("another name", Replacements.copyOf(original, listOf(small.copy(name = "VID_1 party.mp4"))))
    }
}
