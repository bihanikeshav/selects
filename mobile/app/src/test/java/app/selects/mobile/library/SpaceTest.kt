package app.selects.mobile.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import app.selects.mobile.db.Photo
import app.selects.mobile.media.Raws
import app.selects.mobile.video.ShrinkTo
import app.selects.mobile.video.Video
import app.selects.mobile.video.VideoMoments
import app.selects.mobile.video.Videos

class SpaceTest {
    private fun video(id: Long, w: Int, h: Int, mb: Long, seconds: Long, name: String = "VID_$id.mp4") =
        Video(id, "content://media/external/video/media/$id", name, mb * 1024 * 1024, seconds * 1000, w, h, 0, "Camera", "DCIM/Camera/")

    @Test
    fun fourKClipsAreWorthShrinkingAndSmallOnesAreNot() {
        val fourK = video(1, 3840, 2160, 600, 60) // ~80 Mbps camera 4K
        val hd = video(2, 1280, 720, 200, 60)
        val lean = video(3, 1920, 1080, 30, 60) // already ~4 Mbps
        val copy = video(4, 3840, 2160, 600, 60, name = "VID_1 720p.mp4")
        assertTrue(Videos.saving(fourK) > 400L * 1024 * 1024)
        assertEquals(0, Videos.saving(hd))
        assertEquals(0, Videos.saving(lean))
        assertEquals(listOf(1L), Videos.shrinkable(listOf(fourK, hd, lean, copy)).map { it.id })
    }

    @Test
    fun smoothVideoGetsMoreBitsUnlessCappedAt30() {
        assertEquals(4_000_000, ShrinkTo.P720.bitrateFor(30f))
        assertEquals(8_000_000, ShrinkTo.P720.bitrateFor(60f))
        assertEquals(4_000_000, ShrinkTo.P720.copy(fps30 = true).bitrateFor(60f))
    }

    @Test
    fun copiesKeepAboutAThirdOfTheBitsAt1080AndAFifthAt720() {
        // A 4K camera clip at about 44 Mbps.
        val fourK = video(1, 3840, 2160, 315, 60)
        assertTrue(Videos.bitrate(fourK, ShrinkTo.P1080) in 15_000_000..16_000_000)
        assertTrue(Videos.bitrate(fourK, ShrinkTo.P720) in 8_200_000..8_700_000)
        // A lean original stays at the floor.
        assertEquals(8_000_000, Videos.bitrate(video(2, 3840, 2160, 75, 60), ShrinkTo.P1080))
    }

    @Test
    fun portraitAndLandscapeKeepTheirShapeAt720() {
        assertEquals(1280 to 720, Videos.targetSize(3840, 2160))
        assertEquals(720 to 1280, Videos.targetSize(1080, 1920))
        assertEquals(640 to 480, Videos.targetSize(640, 480))
    }

    @Test
    fun theBestStretchWins() {
        val times = (0 until 60).map { it * 1000L + 500 }
        // A good 20 seconds from 30 s in.
        val scores = times.map { if (it in 30_000..49_999) 2.0 else 0.0 }
        val m = VideoMoments.bestWindow(times, scores, 20_000, 60_000)!!
        assertTrue("${m.fromMs}", m.fromMs in 28_000..31_000)
        assertEquals(20_000, m.toMs - m.fromMs)
    }

    @Test
    fun samplesSpreadAcrossLongVideos() {
        val s = VideoMoments.samples(600_000)
        assertTrue(s.size <= VideoMoments.MAX_FRAMES)
        assertTrue(s.last() > 590_000)
        assertEquals(15_000, VideoMoments.windowFor(60_000))
        assertEquals(30_000, VideoMoments.windowFor(3_600_000))
    }

    @Test
    fun rawFilesSplitIntoCopiesAndOldOnes() {
        val now = 400L * 86_400_000
        fun photo(id: Long, name: String, path: String, days: Long) =
            Photo(id, "content://media/external/images/media/$id", name, "ready", null, null, null, "unreviewed", null, taken = now - days * 86_400_000, source = "gallery", relativePath = path, bytes = 30_000_000)
        val paired = photo(1, "20240417_193119.dng", "DCIM/Camera/", 100)
        val jpeg = photo(2, "20240417_193119.jpg", "DCIM/Camera/", 100)
        val old = photo(3, "20240101_101010.dng", "DCIM/Expert RAW/", 200)
        val recent = photo(4, "20250101_101010.dng", "DCIM/Expert RAW/", 10)
        val edited = photo(5, "20240202_101010.dng", "DCIM/Expert RAW/", 200)
        val edit = photo(6, "20240202_101010.jpg", "Pictures/AdobeLightroom/", 150)
        val starred = photo(7, "20240303_101010.dng", "DCIM/Expert RAW/", 200)
        val split = Raws.split(listOf(paired, jpeg, old, recent, edited, edit, starred), setOf(starred.uri), now)
        assertEquals(listOf(1L), split.withCopy.map { it.id })
        assertEquals(listOf(3L), split.alone.map { it.id })
    }
}
