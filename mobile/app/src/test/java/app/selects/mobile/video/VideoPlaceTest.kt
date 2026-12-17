package app.selects.mobile.video

import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VideoPlaceTest {
    @get:Rule val folder = TemporaryFolder()
    private val place = "+30.3285+035.4444/"

    private fun put(file: File) = RandomAccessFile(file, "rw").use { VideoPlace.put(it.channel, it.channel, place) }

    private fun copyOf(name: String) = File("src/test/resources/$name").copyTo(folder.newFile(name), overwrite = true)

    /** The picture data: where it starts and every byte of it. */
    private fun picture(file: File): Pair<Int, ByteArray> {
        val b = file.readBytes()
        var at = 0
        while (at + 8 <= b.size) {
            val size = java.nio.ByteBuffer.wrap(b, at, 4).getInt()
            if (String(b, at + 4, 4, Charsets.US_ASCII) == "mdat") return at to b.copyOfRange(at, at + size)
            at += size
        }
        error("no picture")
    }

    private fun check(name: String) {
        val file = copyOf(name)
        val (at, before) = picture(file)
        assertTrue(put(file))
        val (after, data) = picture(file)
        assertEquals("the picture stays where it was", at, after)
        assertArrayEquals(before, data)
        assertEquals(1, Regex(Regex.escape(place)).findAll(String(file.readBytes(), Charsets.ISO_8859_1)).count())
        // Again changes nothing.
        val once = file.readBytes()
        assertTrue(put(file))
        assertArrayEquals(once, file.readBytes())
        System.getenv("SELECTS_OUT")?.let { file.copyTo(File(it, name), overwrite = true) }
    }

    @Test fun headerAtTheEnd() = check("no-place-end.mp4")

    @Test fun headerAtTheFrontWithSpareRoom() = check("no-place-front.mp4")

    @Test
    fun withoutRoomNothingIsTouched() {
        // A header with the picture straight after it.
        val b = copyOf("no-place-end.mp4").readBytes()
        fun size(at: Int) = java.nio.ByteBuffer.wrap(b, at, 4).getInt()
        val boxes = generateSequence(0) { (it + size(it)).takeIf { n -> n < b.size } }.toList()
        val moov = boxes.first { String(b, it + 4, 4, Charsets.US_ASCII) == "moov" }
        val file = folder.newFile("tight.mp4").apply { writeBytes(b.copyOfRange(moov, moov + size(moov)) + b.copyOfRange(0, moov)) }
        val before = file.readBytes()
        assertFalse(put(file))
        assertArrayEquals(before, file.readBytes())
    }
}
