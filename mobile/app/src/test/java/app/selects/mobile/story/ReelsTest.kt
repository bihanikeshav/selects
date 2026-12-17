package app.selects.mobile.story

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import app.selects.mobile.db.Photo
import app.selects.mobile.video.Video

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReelsTest {
    private val hour = 3_600_000L
    private val start = 1_741_600_000_000L

    private fun photo(id: Long, taken: Long) =
        Photo(id = id, uri = "p$id", name = "p$id", status = "ready", preview = null, score = null, reason = null, decision = "unreviewed", error = null, taken = taken)

    private fun video(id: Long, taken: Long, ms: Long = 10_000, folder: String = "DCIM/Camera/", name: String = "v$id.mp4") =
        Video(id, "v$id", name, 1, ms, 1920, 1080, taken, "Camera", folder)

    private fun pick(id: Long, taken: Long) = StoryPick(photo(id, taken), "", Role.VIEW)

    @Test
    fun onlyTheCamerasVideosFromTheTrip() {
        val photos = listOf(photo(1, start), photo(2, start + 48 * hour))
        val all =
            listOf(
                video(1, start + hour),
                video(2, start - 24 * hour),
                video(3, start + hour, folder = "Android/media/com.whatsapp/"),
                video(4, start + hour, ms = 1_500),
                video(5, start + hour, name = "v1 cut.mp4"),
                video(6, start + 49 * hour),
            )
        assertEquals(listOf(1L, 6L), Reels.tripVideos(all, photos).map { it.id })
        assertTrue(Reels.tripVideos(all, emptyList()).isEmpty())
    }

    @Test
    fun theOpenerStaysFirstAndClipsFallInByTime() {
        // The opener was shot last.
        val picks = listOf(pick(9, start + 9 * hour), pick(1, start + hour), pick(3, start + 3 * hour))
        val out = Reels.order(picks, listOf(Reels.middle(video(7, start + 4 * hour), 3_000), Reels.middle(video(5, start + 2 * hour), 3_000)))
        assertEquals(listOf("p9", "p1", "v5", "p3", "v7"), out.map { if (it is Slide.Shot) it.photo.uri else (it as Slide.Clip).video.uri })
        assertEquals(listOf(0, 1, 2), out.filterIsInstance<Slide.Shot>().map { it.pick })
        assertEquals(1, Reels.order(emptyList(), listOf(Reels.middle(video(1, start), 3_000))).size)
    }

    @Test
    fun clipsPlayOutAndPhotosShareTheRest() {
        val slides = Reels.order((1L..6).map { pick(it, start + it * hour) }, listOf(Reels.middle(video(1, start), 3_000)))
        assertEquals(15_000L, Reels.timing(slides, 15_000).sum())
        // Never a flash or a stall, even when the length asked for does not suit the number of photos.
        assertEquals(6 * 800L + 3_000, Reels.timing(slides, 3_000).sum())
        assertEquals(6 * 3_000L + 3_000, Reels.timing(slides, 60_000).sum())
    }

    @Test
    fun suggestionsAreSpreadOut() {
        val videos = listOf(video(1, start), video(2, start + 60_000), video(3, start + 5 * hour), video(4, start + 30 * hour))
        assertEquals(listOf(1L, 3L), Reels.suggest(videos, listOf(photo(1, start), photo(2, start + 5 * hour)), 2).map { it.id })
    }

    @Test
    fun theMiddleFitsShortVideos() {
        assertEquals(0L to 2_000L, Reels.middle(video(1, start, ms = 2_000), 3_000).let { it.fromMs to it.toMs })
        assertEquals(3_500L to 6_500L, Reels.middle(video(1, start), 3_000).let { it.fromMs to it.toMs })
    }

    @Test
    fun barsLeaveAHoleForTheVideo() {
        val still = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 100, 40)) }
        val bars = Reels.bars(still, 16f / 9, InstaFormat.REEL, FrameFill.COLOUR)
        assertEquals(Color.rgb(200, 100, 40), bars.getPixel(540, 20))
        assertEquals(0, Color.alpha(bars.getPixel(540, 960)))
    }

    @Test
    fun aFillCoversTheWholeFrame() {
        // Half black, half white: the average is grey, and no fill leaves a hole.
        val photo = Bitmap.createBitmap(1600, 600, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        android.graphics.Canvas(photo).drawRect(0f, 0f, 800f, 600f, android.graphics.Paint().apply { color = Color.BLACK })
        assertEquals(127f, Color.red(InstaFrames.averageColour(photo)).toFloat(), 4f)
        for (fill in FrameFill.entries) {
            val out = Bitmap.createBitmap(1080, 1350, Bitmap.Config.ARGB_8888)
            InstaFrames.drawFill(android.graphics.Canvas(out), photo, InstaFormat.FEED, fill)
            for (x in listOf(0, 540, 1079)) for (y in listOf(0, 675, 1349)) assertEquals("$fill", 255, Color.alpha(out.getPixel(x, y)))
        }
    }
}
