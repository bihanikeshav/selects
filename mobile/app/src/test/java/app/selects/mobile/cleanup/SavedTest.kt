package app.selects.mobile.cleanup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import app.selects.mobile.video.Replacements

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SavedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val now = 1_765_000_000_000

    private fun photo(id: Int) = "content://media/external/images/media/$id"

    private fun video(id: Int) = "content://media/external/video/media/$id"

    private fun item(uri: String, bytes: Long) = ClearedItem(0, uri, "", bytes, 0, false)

    @Test
    fun whatWasFreedBeforeStaysInTheTotal() {
        context.getSharedPreferences("saved", 0).edit().putLong("bytes", 1_000).putInt("items", 10).commit()
        Saved.add(context, listOf(Saved.Entry(photo(1), Saved.Kind.CLEARED, 200), Saved.Entry(video(1), Saved.Kind.VIDEO, 500)), now)
        val t = Saved.totals(context, now)
        assertEquals(1_700, t.bytes)
        assertEquals(12, t.items)
        assertEquals(700, t.thisMonth)
        assertEquals(Saved.Part(1_000, 10), t.earlier)
        assertEquals(Saved.Part(500, 1), t.parts[Saved.Kind.VIDEO])
        assertEquals(0, Saved.totals(context, now + 40 * 86_400_000L).thisMonth)
    }

    @Test
    fun aRestoredOriginalTakesOffOnlyWhatItCounted() {
        // A photo and a video with the same number are two things.
        Saved.add(context, listOf(Saved.Entry(photo(7), Saved.Kind.CLEARED, 200), Saved.Entry(video(7), Saved.Kind.VIDEO, 500)), now)
        Saved.restored(context, listOf(item(video(7), 900)))
        val t = Saved.totals(context, now)
        assertEquals(200, t.bytes)
        assertEquals(1, t.items)
        assertEquals(200, t.thisMonth)
        assertNull(t.parts[Saved.Kind.VIDEO])
        // Cleared again, it counts again.
        Saved.add(context, listOf(Saved.Entry(video(7), Saved.Kind.VIDEO, 500)), now)
        assertEquals(700, Saved.totals(context, now).bytes)
    }

    @Test
    fun restoringSomethingFromBeforeTheListNeverGoesBelowZero() {
        context.getSharedPreferences("saved", 0).edit().putLong("bytes", 100).putInt("items", 1).commit()
        Saved.restored(context, listOf(item(photo(3), 900)))
        assertEquals(Saved.Totals(), Saved.totals(context, now))
    }

    @Test
    fun aSmallerCopyThatStaysIsNotCountedAsFreed() {
        val done = Replacements.Done(1, video(1), "c", 10, Replacements.VIDEO, originalBytes = 1_000, copyBytes = 300)
        assertEquals(700, Saved.freedBy(done))
        assertEquals(10, Saved.freedBy(done.copy(copyBytes = 0)))
    }
}
