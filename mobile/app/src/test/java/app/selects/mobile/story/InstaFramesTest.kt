package app.selects.mobile.story

import app.selects.mobile.faces.Face
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InstaFramesTest {
    private fun face(x: Float, y: Float, w: Float = 0.1f, h: Float = 0.1f) = Face(1, 1, x, y, w, h, 0.9f, 100, 0f, null, null, null)

    @Test
    fun portraitPhotoCropsToFeedAroundTheFaces() {
        // 3:4 portrait into 4:5: keeps 94% of the height, so it crops.
        val frame = InstaFrames.auto(0.75f, InstaFormat.FEED, listOf(face(0.45f, 0.05f)))
        assertFalse(frame.fit)
        val win = InstaFrames.window(0.75f, InstaFormat.FEED, frame)
        assertEquals(0f, win.top, 1e-4f) // A face at the very top pulls the window up to the edge.
        assertEquals(1f, win.width(), 1e-4f)
        assertEquals(0.9375f, win.height(), 1e-3f)
    }

    @Test
    fun wideLandscapeIsShownWholeInAStory() {
        assertTrue(InstaFrames.auto(1.5f, InstaFormat.STORY).fit)
        // 4:3 into 4:5 keeps 60%: still a crop, centred on the face. 16:9 does not.
        assertTrue(InstaFrames.auto(16f / 9, InstaFormat.FEED).fit)
        val frame = InstaFrames.auto(4f / 3, InstaFormat.FEED, listOf(face(0.7f, 0.3f)))
        assertFalse(frame.fit)
        val win = InstaFrames.window(4f / 3, InstaFormat.FEED, frame)
        assertTrue(win.left > 0.3f && win.right <= 1f)
    }

    @Test
    fun dragsStayInsideThePhoto() {
        val start = InstaFrame(false, 0.5f, 0.5f)
        val moved = InstaFrames.moved(4f / 3, InstaFormat.FEED, start, dx = -5f, dy = 0f)
        val win = InstaFrames.window(4f / 3, InstaFormat.FEED, moved)
        assertEquals(1f, win.right, 1e-4f)
    }

    @Test
    fun captionListsPlacesOnce() {
        assertEquals("Nepal · 10–15 Jun ’26\nKathmandu → Pokhara", InstaFrames.caption("Nepal", "10–15 Jun ’26", listOf("Kathmandu", "Kathmandu", "Pokhara", "", "Nepal")))
    }
}
