package app.selects.mobile.gallery

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import app.selects.mobile.db.MediaEntry
import app.selects.mobile.db.Photo

/** The scan's metadata step reads the SEF trailer through the content resolver. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SefBackfillTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    /** A fake camera file: 200 KB of image bytes followed by a real burst trailer. */
    private fun cameraFile(resource: String): File {
        val tail =
            javaClass.getResourceAsStream("/sef/$resource.jpg.tail")?.use { it.readBytes() }
                ?: File("src/test/resources/sef/$resource.jpg.tail").readBytes()
        return File(app.cacheDir, "$resource.jpg").apply { writeBytes(ByteArray(200_000) { (it % 251).toByte() } + tail) }
    }

    private fun cached(entry: MediaEntry, version: Int) =
        Photo(1, entry.uri, entry.name, "ready", null, 80, null, "keep", null, taken = 123, bytes = entry.bytes,
            modified = entry.modified, latitude = 12.0, longitude = 34.0, metadataVersion = version)

    @Test
    fun alreadyScannedPhotosGetOnlyTheTrailerRead() {
        val file = cameraFile("burst_best")
        val entry = MediaEntry(Uri.fromFile(file).toString(), "20260404_164714_001.jpg", taken = 0, bytes = 7, modified = 1, relativePath = "DCIM/Camera/")
        val result = MediaAccess.metadata(app, entry, cached(entry, 2), locationAllowed = true)
        assertTrue(result.metadataRead)
        assertEquals("1439714689", result.burstId)
        assertTrue(result.burstBest)
        // Dates and location come from the cache, not a new EXIF read.
        assertEquals(123, result.taken)
        assertEquals(12.0, result.latitude!!, 0.0)

        // Once at version 4 the file is never opened again; the cached burst is used.
        file.delete()
        val again = MediaAccess.metadata(app, entry, cached(entry, 4).copy(burstId = "1439714689", burstBest = true), locationAllowed = true)
        assertEquals("1439714689", again.burstId)
        assertTrue(again.burstBest)
    }

    @Test
    fun newCameraPhotosReadTheTrailerWithTheirDates() {
        val file = cameraFile("burst_frame")
        val entry = MediaEntry(Uri.fromFile(file).toString(), "20260404_164714_002.jpg", taken = 99, bytes = 7, modified = 1, relativePath = "DCIM/Camera/")
        val noLocation = MediaAccess.metadata(app, entry, null, locationAllowed = false)
        assertTrue(noLocation.metadataRead)
        assertEquals("1439714689", noLocation.burstId)
        assertFalse(noLocation.burstBest)
        val full = MediaAccess.metadata(app, entry, null, locationAllowed = true)
        assertEquals("1439714689", full.burstId)
    }

    @Test
    fun nonCameraPhotosAreNeverOpenedForTheTrailer() {
        val file = cameraFile("burst_best")
        val entry = MediaEntry(Uri.fromFile(file).toString(), "IMG-WA0001.jpg", bytes = 7, modified = 1, relativePath = "Pictures/WhatsApp/")
        val result = MediaAccess.metadata(app, entry, cached(entry, 2), locationAllowed = true)
        assertTrue(result.metadataRead)
        assertNull(result.burstId)
    }
}
