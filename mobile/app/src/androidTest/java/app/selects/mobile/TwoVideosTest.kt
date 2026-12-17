package app.selects.mobile

import android.graphics.Bitmap
import android.os.Debug
import android.util.Log
import androidx.activity.compose.setContent
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.selects.mobile.ui.CompareContent
import app.selects.mobile.ui.CompareLayout
import app.selects.mobile.ui.SelectsTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import app.selects.mobile.db.Photo
import app.selects.mobile.gallery.MediaAccess
import app.selects.mobile.video.Replacements

/**
 * A 4K original and its 1080p copy playing together, both at a phone camera's bitrate. Needs
 * big.mp4 and small.mp4 in /data/local/tmp (see scripts/two_videos_check.sh); skipped without them.
 */
@RunWith(AndroidJUnit4::class)
class TwoVideosTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val big = File("/data/local/tmp/big.mp4")
    private val small = File("/data/local/tmp/small.mp4")

    private fun heap(): Long = Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) / 1048576 }

    @Test
    fun playTogetherWithoutFillingMemory() {
        assumeTrue(big.canRead() && small.canRead())
        val context = instrumentation.targetContext
        MediaAccess.permissions().forEach { instrumentation.uiAutomation.grantRuntimePermission(context.packageName, it) }
        val item = Replacements.Done(1, "file://$big", "file://$small", 0, Replacements.VIDEO, big.length(), small.length())
        val photo = Photo(id = 1, uri = "file://$big", name = "big", status = "ready", preview = null, score = null, reason = null, decision = "unreviewed", error = null, taken = 1, source = "gallery")
        ActivityScenario.launch(MainActivity::class.java).use { app ->
            Thread.sleep(8_000)
            Runtime.getRuntime().gc()
            Thread.sleep(1_000)
            val before = heap()
            app.onActivity { it.setContent { SelectsTheme { CompareContent(item, photo, false, {}, {}, CompareLayout.SIDE) } } }
            var peak = before
            for (i in 0 until 80) {
                Thread.sleep(500)
                peak = maxOf(peak, heap())
                if (i % 8 == 0) Log.i("TWOVIDEOS", "second ${i / 2}: heap ${heap()} MB of ${Runtime.getRuntime().maxMemory() / 1048576}, native ${Debug.getNativeHeapAllocatedSize() / 1048576} MB")
            }
            instrumentation.uiAutomation.takeScreenshot()?.let { shot ->
                File(context.getExternalFilesDir(null), "two-videos.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            Log.i("TWOVIDEOS", "before $before MB, peak $peak MB")
            assertEquals(Lifecycle.State.RESUMED, app.state)
            assertTrue("Two players took ${peak - before} MB", peak - before < 130)
        }
    }
}
