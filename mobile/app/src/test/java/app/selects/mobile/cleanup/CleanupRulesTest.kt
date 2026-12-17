package app.selects.mobile.cleanup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.selects.mobile.db.Photo

/** The Clean up rules tuned on the owner's library (Oct 2026): what must and must not be flagged. */
class CleanupRulesTest {
    private fun photo(
        id: Long,
        name: String = "$id.jpg",
        album: String = "Camera",
        path: String = "DCIM/Camera/",
        grid: String = "808080".repeat(64),
        detail: Double = 0.01,
        clipped: Double = 0.0,
        taken: Long = id * 1000,
    ) = Photo(
        id, "content://media/external/images/media/$id", name, "ready", null, null, null, "unreviewed", null,
        taken = taken, album = album, albumId = album, bytes = 100, source = "gallery", visualHash = "0",
        visual = grid, detail = detail, clipped = clipped, aspect = 1.333, relativePath = path,
    )

    /** An 8x8 grid that is black except for [lit] cells of [level] grey. */
    private fun dark(lit: Int = 0, level: Int = 200): String =
        (0 until 64).joinToString("") { if (it < lit) "%02x%02x%02x".format(level, level, level) else "020202" }

    private val day = 86_400_000L

    @Test
    fun aPocketShotIsBlankButTheMoonIsNot() {
        assertTrue(Cleanup.blank(photo(1, grid = dark())))
        assertFalse(Cleanup.blank(photo(2, grid = dark(lit = 1))))
        // A drawing on white has lines (detail); an empty white frame has none.
        val white = "fafafa".repeat(64)
        assertTrue(Cleanup.blank(photo(3, grid = white, detail = 0.0)))
        assertFalse(Cleanup.blank(photo(4, grid = white, detail = 0.02)))
    }

    @Test
    fun blankShotsPileHoldsOnlyEmptyFrames() {
        val groups = Cleanup.suggestions(listOf(photo(1, grid = dark(), clipped = 1.0), photo(2, grid = dark(lit = 2), clipped = 0.95)))
        assertEquals(listOf(1L), groups.single { it.kind == Cleanup.EXPOSURE }.candidates.map { it.id })
    }

    @Test
    fun softPhotosWithASubjectAreNotBlurry() {
        val soft = photo(1, detail = 0.0001)
        assertTrue(Cleanup.smoothOnPurpose(soft, mapOf("animal" to 0.95f)))
        assertTrue(Cleanup.smoothOnPurpose(soft, mapOf("people" to 0.9f)))
        assertTrue(Cleanup.smoothOnPurpose(soft, mapOf("landscape" to 0.9f)))
        assertTrue(Cleanup.smoothOnPurpose(soft, mapOf("night" to 0.95f)))
        // An empty grey sky, and a pocket shot even with someone in it, are not.
        assertFalse(Cleanup.smoothOnPurpose(photo(2, detail = 0.00002), mapOf("landscape" to 0.9f)))
        assertFalse(Cleanup.smoothOnPurpose(soft, mapOf("people" to 0.8f, "accidental" to 0.9f)))
    }

    @Test
    fun blurryPileSkipsFogButKeepsShake() {
        val fog = photo(1, detail = 0.0001)
        val shake = photo(2, detail = 0.0001)
        val untaggedFog = photo(3, detail = 0.0001)
        val untaggedNothing = photo(4, detail = 0.00002)
        val tags = mapOf(1L to mapOf("landscape" to 0.9f), 2L to mapOf("panning" to 0.9f))
        val groups = Cleanup.suggestions(listOf(fog, shake, untaggedFog, untaggedNothing), tagsOf = { tags[it] })
        assertEquals(listOf(2L, 4L), groups.single { it.kind == Cleanup.LOW_DETAIL }.candidates.map { it.id }.sorted())
    }

    @Test
    fun anEditAndItsOriginalAreNotSavedTwice() {
        val original = photo(1, "20240421_090802.jpg")
        val edit = photo(2, "20240421_090802.jpg", album = "AdobeLightroom", path = "Pictures/AdobeLightroom/", taken = 1000 + 30 * day)
        val snapseed = photo(3, "20240421_090802-01.jpeg", album = "Snapseed", path = "Pictures/Snapseed/")
        val raw = photo(4, "20240421_090802.dng", album = "Raw", path = "DCIM/Raw/")
        assertTrue(Cleanup.version(original, edit))
        assertTrue(Cleanup.version(original, snapseed))
        assertTrue(Cleanup.version(raw, original))
        // A WhatsApp re-save has a new name: still a copy.
        assertFalse(Cleanup.version(original, photo(5, "IMG-20240501-WA0003.jpg", album = "WhatsApp Images")))
        assertTrue(Cleanup.suggestions(listOf(original, edit)).none { it.kind == Cleanup.RESAVED || it.kind == Cleanup.SIMILAR })
    }

    @Test
    fun darkScreenshotsWithTheSameLayoutAreNotCopies() {
        val grid = (0 until 64).joinToString("") { if (it % 9 == 0) "404040" else "141414" }
        val wa = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/"
        val a = photo(1, "IMG-20250831-WA0005.jpg", album = "WhatsApp Images", path = wa, grid = grid)
        val b = photo(2, "IMG-20250929-WA0013.jpg", album = "WhatsApp Images", path = wa, grid = grid, taken = 1000 + 40 * day)
        assertTrue(Cleanup.suggestions(listOf(a, b)).none { it.kind == Cleanup.RESAVED })
    }

    @Test
    fun screensAreOnlyCopiesWhenTheFilesMatch() {
        val grid = (0 until 64).joinToString("") { if (it % 5 == 0) "e0e0e0" else "a0a0a0" }
        val a = photo(1, "IMG-1.jpg", album = "WhatsApp Images", grid = grid)
        val b = photo(2, "IMG-2.jpg", album = "Download", path = "Download/", grid = grid, taken = 1000 + 40 * day)
        assertTrue(Cleanup.suggestions(listOf(a, b)).any { it.kind == Cleanup.RESAVED })
        val screen = mapOf("screen" to 0.9f)
        assertTrue(Cleanup.suggestions(listOf(a, b), tagsOf = { screen }).none { it.kind == Cleanup.RESAVED })
    }
}
