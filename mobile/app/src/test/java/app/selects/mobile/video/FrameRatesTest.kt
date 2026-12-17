package app.selects.mobile.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FrameRatesTest {
    private val context = RuntimeEnvironment.getApplication()

    /** A minute of 4K, at 60 fps unless told otherwise. */
    private fun clip(fps: Float = 60f, width: Int = 3840, height: Int = 2160, bytes: Long = 450_000_000) = Video(1, "content://v/1", "a.mp4", bytes, 60_000, width, height, 1, "Camera", "DCIM/Camera/", 5, fps)

    @Before
    fun clean() {
        java.io.File(context.filesDir, "framerates.tsv").delete()
        FrameRates.forget()
    }

    @Test
    fun thirtyFramesMakeASmallerCopyOfASixtyFrameVideo() {
        val keep = Videos.estimate(clip(), ShrinkTo.P1080)
        val half = Videos.estimate(clip(), ShrinkTo.P1080.copy(fps30 = true))
        assertTrue("$half of $keep", half < keep * 0.7)
        assertEquals("nothing to drop", Videos.estimate(clip(30f), ShrinkTo.P1080), Videos.estimate(clip(30f), ShrinkTo.P1080.copy(fps30 = true)))
    }

    @Test
    fun fullHdCanLoseFramesWithoutLosingSize() {
        val hd = clip(60f, 1920, 1080, 300_000_000)
        assertEquals(0L, Videos.saving(hd, ShrinkTo.P1080))
        assertTrue(Videos.saving(hd, ShrinkTo.P1080.copy(fps30 = true)) > 0)
        assertEquals(0L, Videos.saving(hd.copy(fps = 30f), ShrinkTo.P1080.copy(fps30 = true)))
    }

    @Test
    fun aFileIsReadOnceUntilItChanges() {
        var reads = 0
        val v = clip(30f)
        fun read(video: Video) = FrameRates.read(context, listOf(video)) { reads++; 59.94f }
        read(v)
        read(v)
        assertEquals(1, reads)
        FrameRates.forget()
        assertEquals(59.94f, FrameRates.on(context, listOf(v)).single().fps, 0f)
        read(v.copy(modified = 6))
        assertEquals(2, reads)
    }
}
