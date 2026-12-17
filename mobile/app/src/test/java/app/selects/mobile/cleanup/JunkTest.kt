package app.selects.mobile.cleanup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import app.selects.mobile.db.Photo
import app.selects.mobile.gallery.Folders

class JunkTest {
    private val whatsapp = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/"

    private fun photo(id: Long, path: String = whatsapp, album: String = "WhatsApp Images", aspect: Double = 1.0, decision: String = "unreviewed") =
        Photo(id, "content://media/external/images/media/$id", "IMG-$id.jpg", "ready", null, null, null, decision, null,
            album = album, albumId = album, relativePath = path, aspect = aspect, source = "gallery", bytes = 1000)

    private fun kinds(groups: List<CleanupGroup>) = groups.associate { g -> g.kind to g.candidates.map { it.id } }

    @Test
    fun sortsReceivedJunkIntoPiles() {
        val photos = listOf(photo(1), photo(2), photo(3), photo(4))
        val tags = mapOf(
            1L to mapOf("meme" to 0.9f),
            2L to mapOf("poster" to 0.8f),
            3L to mapOf("chatshot" to 0.7f),
            4L to mapOf("people" to 0.95f),
        )
        assertEquals(mapOf(Cleanup.FORWARDS to listOf(1L), Cleanup.POSTERS to listOf(2L), Cleanup.CHATS to listOf(3L)), kinds(Cleanup.junk(photos, tags)))
    }

    @Test
    fun leavesCameraPeopleScreensAndKeptPhotosAlone() {
        val photos = listOf(
            photo(1, path = "DCIM/Camera/", album = "Camera"),
            photo(2, aspect = 0.45),
            photo(3),
            photo(4, decision = "keep"),
        )
        val tags = mapOf(
            1L to mapOf("meme" to 0.9f),
            2L to mapOf("meme" to 0.9f),
            3L to mapOf("greeting" to 0.9f, "group" to 0.85f),
            4L to mapOf("poster" to 0.9f),
        )
        assertTrue(Cleanup.junk(photos, tags).isEmpty())
    }

    @Test
    fun everyUntrackedFolderIsRead() {
        val paths = mapOf(
            "cam" to ("Camera" to "DCIM/Camera/"),
            "wa" to ("WhatsApp Images" to whatsapp),
            "shots" to ("Screenshots" to "Pictures/Screenshots/"),
            "trip" to ("Ladakh" to "DCIM/Ladakh/"),
        )
        assertEquals(setOf("wa", "shots", "trip"), Folders.received(paths, setOf("cam")))
    }
}
