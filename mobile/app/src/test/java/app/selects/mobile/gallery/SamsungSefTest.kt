package app.selects.mobile.gallery

import org.junit.Assert.*
import org.junit.Test

/** Tails (last 1 KB) of real Galaxy S24 Ultra files from the owner's Ladakh trip. */
class SamsungSefTest {
    private fun tail(name: String): ByteArray =
        requireNotNull(javaClass.classLoader!!.getResourceAsStream("sef/$name.tail")) { name }.use { it.readBytes() }

    @Test
    fun burstFramesShareTheCameraGroupIdAndOnlyTheBestIsMarked() {
        val best = SamsungSef.parse(tail("burst_best.jpg"))!!
        val frame = SamsungSef.parse(tail("burst_frame.jpg"))!!
        assertEquals("1439714689", best.burstId)
        assertEquals("1439714689", frame.burstId)
        assertTrue(best.burstBest)
        assertFalse(frame.burstBest)
        assertEquals(1775301434642L, best.utcMillis)
        assertEquals(
            listOf("Color_Display_P3", "Burst_Shot_Info", "Image_UTC_Data", "MCC_Data", "BurstShot_Best_Photo_Info"),
            best.entries.keys.toList(),
        )
        assertEquals("405", best.text("MCC_Data"))
    }

    @Test
    fun ordinaryHeicHasATrailerButNoBurst() {
        val sef = SamsungSef.parse(tail("plain.heic"))!!
        assertNull(sef.burstId)
        assertFalse(sef.burstBest)
        assertEquals(1775301455671L, sef.utcMillis)
        assertEquals("1", sef.text("Camera_Capture_Mode_Info"))
        assertFalse(sef.selfie)
        assertTrue(SamsungSef.parse(tail("selfie.heic"))!!.selfie)
        assertTrue(SamsungSef.parse(tail("video_snapshot.jpg"))!!.videoSnapshot)
    }

    @Test
    fun filesWithoutATrailerOrWithGarbageAreIgnored() {
        assertNull(SamsungSef.parse(tail("no_sef.jpg")))
        assertNull(SamsungSef.extent(tail("no_sef.jpg")))
        assertNull(SamsungSef.parse(ByteArray(0)))
        // "SEFT" with a directory length pointing outside the buffer.
        val bad = ByteArray(32) + byteArrayOf(0x7f, 0, 0, 0) + "SEFT".toByteArray()
        assertNull(SamsungSef.parse(bad))
        // A corrupt entry offset is skipped, not thrown.
        val corrupt = tail("burst_best.jpg").copyOf()
        val sefh = corrupt.size - 8 - 72
        corrupt[sefh + 12 + 4] = 0x7f
        corrupt[sefh + 12 + 7] = 0x7f
        assertEquals(4, SamsungSef.parse(corrupt)!!.entries.size)
    }

    @Test
    fun extentSaysHowMuchOfTheFileEndToRead() {
        val full = tail("burst_best.jpg")
        // 8-byte footer + 72-byte directory + the farthest entry 165 bytes before it.
        assertEquals(245, SamsungSef.extent(full))
        val short = full.copyOfRange(full.size - 100, full.size)
        assertEquals(245, SamsungSef.extent(short))
        // Entries outside a short read are skipped.
        assertTrue(SamsungSef.parse(short)!!.entries.isEmpty())
        assertEquals("1439714689", SamsungSef.parse(full.copyOfRange(full.size - 245, full.size))!!.burstId)
    }

    @Test
    fun onlyCameraJpegAndHeicAreCandidates() {
        assertTrue(SamsungSef.candidate("20260404_164714_001.jpg", "DCIM/Camera/"))
        assertTrue(SamsungSef.candidate("20260404_164735.HEIC", "DCIM/Camera/"))
        assertFalse(SamsungSef.candidate("20260404_164753.mp4", "DCIM/Camera/"))
        assertFalse(SamsungSef.candidate("IMG-20260404-WA0001.jpg", "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/"))
        assertFalse(SamsungSef.candidate("Screenshot_20260404.png", "DCIM/Screenshots/"))
        assertTrue(SamsungSef.candidate("20260404_164714_001.jpg", "", album = "Camera"))
    }
}
